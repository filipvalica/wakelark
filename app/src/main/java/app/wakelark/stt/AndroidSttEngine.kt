package app.wakelark.stt

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionService
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import app.wakelark.audio.SpeechRecognizerGate
import app.wakelark.util.AppLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/**
 * STT engine over Android's built-in SpeechRecognizer: one listen at a time, free, system-level.
 *  - End of speech: a fallback timed by [EndpointPolicy], because OEM recognizers cut off after 1-2 s of silence
 *    whatever EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS says.
 *  - Partial segments are banked, so words heard before a restart or an error are not lost.
 *  - Retries: [SttRetryPolicy] for network errors, [RecognizerRetry] for the recognizer's own errors.
 *  - An RMS-based silence cutoff (onRmsChanged) takes over after 15 s of listening.
 */
class AndroidSttEngine(
    private val context: Context,
    private val recognizerOwner: String = "stt"
) : RecognitionListener {
    sealed class State {
        object Idle : State()
        object Loading : State()
        object Ready : State()
        object Listening : State()
        data class Error(val msg: String) : State()
    }

    companion object {
        private const val TAG = "AndroidSttEngine"
        private const val RECOGNIZER_COOLDOWN_MS = 650L
        // Safety net for a hung session only; must be well past any real utterance (20 s cut a user off
        // 18 s into a long thought). The end-of-speech wait is EndpointPolicy's.
        private const val SESSION_HARD_TIMEOUT_MS = 60000L
        // Custom VAD constants — tune on-device, no Settings exposure needed
        private const val SILENCE_THRESHOLD_DB = 2.0f   // RMS dB below which is silence
        // After minimum utterance length elapses, custom VAD takes over from OEM VAD
        private const val CUSTOM_VAD_POLL_INTERVAL_MS = 200L
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private val mainHandler = Handler(Looper.getMainLooper())

    private var silenceTimeoutSeconds: Int = 5
    /** Callback for real-time audio visualization (Debug Panel) */
    var onRmsChanged: ((Float) -> Unit)? = null
    /** Optional callback for diagnostics that want to surface partial recognition text. */
    var onPartialText: ((String) -> Unit)? = null

    /** Settings, "Pause allowed mid-answer". */
    var answerPauseMs: Long = EndpointPolicy.DEFAULT_ANSWER_PAUSE_MS
    /** Patience's quick-command wait (Settings, Patience). */
    var shortGraceMs: Long = EndpointPolicy.SHORT_GRACE_MS

    /**
     * Why the last session ended, for VoiceService and the log: "final", "pause", "answer-pause",
     * "no-speech", "hard-timeout", "vad", "error". After "answer-pause" the long wait has
     * already been spent, so VoiceService does not add its long-turn continuation on top.
     */
    var lastEndpoint = ""
        private set

    /**
     * Set when the last result was the last partial promoted [EndpointPolicy.PROMOTE_WAIT_MS] after Google's end of
     * speech, with this much of the answer-pause still unspent. VoiceService listens on it instead of sending,
     * so the sentence is not cut where Google stopped hearing. 0 for a real final or a fully spent wait.
     */
    var earlyPromoteRemainingMs = 0L
        private set

    /** The recognizer's error code for the last session (SpeechRecognizer.ERROR_*), 0 when it ended without one. */
    var lastErrorCode = 0
        private set

    /** Words from the user's list in Settings, added to the recognizer hints. */
    var extraHints: List<String> = emptyList()
    private var speechStartedAt = 0L
    /** How many times Google reported the start of speech in this session; 2 or more means he carried on after a pause. */
    private var speechBegins = 0
    /** When words first came and last changed, when Google last reported speech starting, and how many runs of words were
     *  split by a pause. Noise makes Google's speech start and end flap with no words, so the pause and "carried on after a
     *  pause" are read from the words. */
    private var firstWordsAt = 0L
    private var lastWordsAt = 0L
    private var lastBeginAt = 0L
    private var wordRuns = 0
    private var endedSinceWords = false

    /** The words heard so far: banked segments plus the current partial. */
    private fun heardSoFar() = (bankedSegments.toString() + " " + (lastPartialText ?: "")).trim()

    private fun currentGraceMs(): Long {
        val words = heardSoFar()
        val speechMs = when {
            lastWordsAt != 0L -> lastWordsAt - firstWordsAt
            speechStartedAt == 0L -> 0L
            else -> SystemClock.elapsedRealtime() - speechStartedAt
        }
        val resumed = if (lastWordsAt != 0L) wordRuns > 1 else speechBegins > 1
        val base = EndpointPolicy.graceMs(words, speechMs, answerPauseMs, resumed = resumed, shortGraceMs = shortGraceMs)
        // Just after a route change or reconnect the path is still settling: a longer end-of-speech wait, except for a finished command.
        val settle = if (EndpointPolicy.isCompleteCommand(words)) 0L else app.wakelark.audio.RouteSettle.graceBonusMs(SystemClock.elapsedRealtime())
        return base + settle
    }

    /** The last session heard sound it took for speech, even if no words came back. */
    var lastHeardSpeech = false
        private set

    private fun endpoint(reason: String, detail: String = "") {
        lastEndpoint = reason
        lastHeardSpeech = speechStartedAt != 0L
        val speechMs = if (speechStartedAt == 0L) 0L else SystemClock.elapsedRealtime() - speechStartedAt
        AppLogger.i(TAG, "STT endpoint[$sttListenEpoch] reason=$reason speech=${speechMs}ms$detail")
    }

    fun setSilenceTimeout(seconds: Int) {
        silenceTimeoutSeconds = seconds
        AppLogger.d(TAG, "Silence timeout updated to $seconds")
    }

    /**
     * Set when the recognizer hit a hard error (service disconnected etc.). Callers rebuild
     * the recognizer before the next listen only when this is set. v10 rebuilt it before
     * EVERY listen, and starting a freshly created recognizer before its service had bound
     * produced error 11 (speech service disconnected) several times an hour, each costing a
     * 3 s watchdog retry: the 4-5 s gap heard before "Listening".
     */
    @Volatile var needsReload = false

    private var lastResultAt = 0L

    // A network error mid-request is retried (SttRetryPolicy) instead of ending the turn.
    private var netRetryAttempt = 0
    private var netFirstErrorAt = 0L
    private var preferOffline = false
    private var internalRetry = false
    private var netRetryRunnable: Runnable? = null
    /** Retries of the recognizer's own client errors for this request ([app.wakelark.stt.RecognizerRetry]); reset by a fresh request. */
    private var clientRetryAttempt = 0
    /** Milliseconds since the app's own action (a directive result, a screen opened) that could have taken the mic; set by the service. */
    var sinceOwnActionMs: () -> Long = { Long.MAX_VALUE }

    /** Listen again after [delayMs]; replaces any retry already waiting. */
    private fun scheduleRetry(delayMs: Long) {
        cancelNetRetry()
        val retry = Runnable {
            netRetryRunnable = null
            internalRetry = true
            startListening()
        }
        netRetryRunnable = retry
        mainHandler.postDelayed(retry, delayMs)
    }

    private fun cancelNetRetry() {
        netRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        netRetryRunnable = null
        internalRetry = false
    }

    /**
     * Speech Google recognized in an earlier segment of this session. Its partials can reset
     * to empty mid-session and start a new segment, and the final result then holds only
     * the last segment: 2026-10-24 12:16:50 "well I think you're overestimating my
     * short-term memory" was heard as partials and silently dropped from the final "I know
     * you". Each segment is banked when the partials reset, and prepended on delivery.
     */
    private var bankedSegments = StringBuilder()

    /** The last result was the recognizer's last partial, used because the final came back blank (ReplySeek.mayRun). */
    @Volatile var lastResultPromoted = false
        private set

    private fun deliverResult(text: String, promoted: Boolean = false) {
        lastResultPromoted = promoted
        lastResultAt = android.os.SystemClock.elapsedRealtime()
        val banked = bankedSegments.toString().trim()
        bankedSegments.setLength(0)
        // Google's final sometimes holds every segment itself: then nothing is prepended.
        val full = SttSegments.join(banked, text)
        if (banked.isNotEmpty()) AppLogger.i(TAG, "STT trace[$sttListenEpoch] ${if (full.trim() == text.trim() && !text.trim().startsWith(banked.trim(), ignoreCase = true)) "dropped" else "prepended"} banked segment: '$banked'")
        onTextResult?.invoke(full)
    }

    fun reloadRecognizer() {
        needsReload = false
        val hadRecognizer = recognizer != null
        resetRecognizer()
        _state.value = if (recognizer != null) State.Ready else State.Error("No speech recognition service is installed")
        AppLogger.i(TAG, "STT recognizer reloaded (hadRecognizer=$hadRecognizer)")
    }

    private var recognizer: SpeechRecognizer? = null
    var onTextResult: ((String) -> Unit)? = null
    /** True once a recognizer object exists (init or reset); false only while none could be created or mid-reset. Gates startListening(). */
    private var recognizerReady = false
    private var pendingStartRetry: Runnable? = null
    private var sessionActive = false
    private var finalResultDelivered = false
    private var lastPartialText: String? = null
    private var finalResultFallbackRunnable: Runnable? = null
    private var sessionHardTimeoutRunnable: Runnable? = null

    /** Monotonic id for compact STT diagnostic logs (Step 0.5). */
    private var sttListenEpoch = 0L
    private var firstPartialLogged = false

    // --- Custom VAD state (Item 2) ---
    /** Timestamp (System.currentTimeMillis()) of the last speech above SILENCE_THRESHOLD_DB */
    private var lastSpeechRmsTime: Long = 0L
    /** Set true after EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS elapses — enables custom VAD polling */
    private var customVadActive: Boolean = false
    /** Polling runnable for custom VAD silence detection */
    private var customVadRunnable: Runnable? = null
    /** The 15 s activation posted by startListening; removed with the rest of the VAD state. */
    private var customVadActivateRunnable: Runnable? = null

    /** Fired when the recognizer is actually capturing audio — the moment to play the "speak now" cue. */
    var onReadyForSpeechCallback: (() -> Unit)? = null

    /** Fires when a start dies (error 11, busy, client) before onReadyForSpeech. */
    var onStartFailedCallback: (() -> Unit)? = null
    private var readySinceStart = false
    /** Fired when the recognizer hears speech start (cancels the follow-up no-speech timer). */
    var onSpeechBeginCallback: (() -> Unit)? = null
    /** Called with the result code when the audio-focus request for a listen is not granted. */
    var onFocusDenied: ((Int) -> Unit)? = null

    fun init() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            val err = "Speech recognition not available on this device"
            _state.value = State.Error(err)
            AppLogger.e(TAG, err)
            return
        }
        recognizer = createRecognizer()?.apply {
            setRecognitionListener(this@AndroidSttEngine)
        }
        if (recognizer == null) {
            val err = "No speech recognition service is installed"
            _state.value = State.Error(err)
            AppLogger.e(TAG, err)
            return
        }
        recognizerReady = true
        _state.value = State.Ready
        AppLogger.i(TAG, "Android STT Ready")
    }

    /**
     * Starts one listen, in this order:
     *  1. The recognizer gate: inside another owner's cooldown the start is posted again later.
     *  2. No recognizer yet: try again in 3 s, then rebuild it, then report an error.
     *  3. Transient audio focus (a refusal goes to onFocusDenied) and the headset link.
     *  4. The recognizer intent: language, partial results, silence lengths, minimum length and the word hints.
     *  5. Fresh session state. A start that is not one of our own retries also resets the retry counts.
     *  6. Start, then the 60 s hard timeout and the RMS silence cutoff that takes over after 15 s.
     */
    fun startListening() {
        if (!SpeechRecognizerGate.tryAcquire(recognizerOwner, RECOGNIZER_COOLDOWN_MS)) {
            val retryDelayMs = SpeechRecognizerGate.suggestedRetryDelayMs(RECOGNIZER_COOLDOWN_MS, 250L)
            AppLogger.w(
                TAG,
                "startListening() deferred for $recognizerOwner — ${SpeechRecognizerGate.blockedReason(recognizerOwner, RECOGNIZER_COOLDOWN_MS)}"
            )
            pendingStartRetry?.let { mainHandler.removeCallbacks(it) }
            pendingStartRetry = Runnable {
                pendingStartRetry = null
                startListening()
            }
            mainHandler.postDelayed(pendingStartRetry!!, retryDelayMs)
            return
        }

        if (!recognizerReady) {
            SpeechRecognizerGate.release(recognizerOwner)
            AppLogger.w(TAG, "startListening() called but no recognizer yet — retrying in 3s")
            pendingStartRetry?.let { mainHandler.removeCallbacks(it) }
            pendingStartRetry = Runnable {
                pendingStartRetry = null
                if (recognizerReady) {
                    AppLogger.i(TAG, "Recognizer became ready within 3s — retrying startListening()")
                    startListening()
                    return@Runnable
                }

                AppLogger.e(TAG, "Recognizer not ready after 3s — forcing error recovery")
                SpeechRecognizerGate.release(recognizerOwner)
                resetRecognizer()
                if (recognizerReady) {
                    AppLogger.i(TAG, "Recovery successful — retrying startListening()")
                    startListening()
                } else {
                    _state.value = State.Error("Recognizer recovery failed")
                }
            }
            mainHandler.postDelayed(pendingStartRetry!!, 3000L)
            return
        }
        pendingStartRetry?.let {
            mainHandler.removeCallbacks(it)
            pendingStartRetry = null
        }
        // Pre-warm the audio path so SpeechRecognizer actually receives audio.
        // Without this, onBeginningOfSpeech() never fires on many OEM builds (Samsung, etc.)
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
        if (audioManager == null) {
            AppLogger.e(TAG, "Failed to get AudioManager service")
        } else {
            // Transient, so Audible or YouTube Music pause while we listen and resume on their own
            // when the conversation ends (focus is abandoned in VoiceService). Plain GAIN told
            // them the loss was permanent, so they stayed paused.
            val focus = audioManager.requestAudioFocus(app.wakelark.diag.AudioDiagnostics.focusListener, android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            if (focus != android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                // Android refuses focus while a phone call is live; VoiceService decides what that means.
                AppLogger.w(TAG, "Audio focus not granted (result=$focus)")
                onFocusDenied?.invoke(focus)
            }

            // SCO is held for the whole conversation by ConversationAudio; acquire() is idempotent and covers STT started outside a wake flow.
            app.wakelark.audio.ConversationAudio.acquire(context)
        }

        // Reset custom VAD state for new session
        lastSpeechRmsTime = 0L
        customVadActive = false

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, SpeechLocale.tag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            if (preferOffline) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            // EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS is a hint, not guaranteed.
            // OEM implementations often treat EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS
            // as the effective threshold — set both to the same value to actually honor the configured timeout.
            val timeoutMs = silenceTimeoutSeconds * 1000L
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, timeoutMs)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, timeoutMs)
            // Add redundant string literal keys for OEM compatibility
            putExtra("android.speech.extras.SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS", timeoutMs)
            putExtra("android.speech.extras.SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS", timeoutMs)
            
            // Dictation mode often improves silence tolerance on modern Android versions
            putExtra("android.speech.extra.DICTATION_MODE", true)

            // Minimum utterance length — prevents recognizer from returning before user finishes a phrase.
            // Must be large enough that normal continuous speech (mid-sentence) doesn't trigger it.
            // Bug 2 root cause: 3000ms was too short — recognizer fires after 3s of continuous speech
            // even if the user is mid-sentence with no pause. Raised to 15000ms (15 seconds).
            // This is the single highest-impact fix for the silence-cutoff bug.
            // The silence timeout (EXTRA_COMPLETE_SILENCE_LENGTH_MILLIS) still fires when the user pauses.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 15000L)
            // Redundant int-keyed extra for OEM implementations that only check the int form
            putExtra("android.speech.extras.SPEECH_INPUT_MINIMUM_LENGTH_MILLIS", 15000)
            // NOTE: EXTRA_DICTATION_EXTRA_INPUT_PREVIEW is NOT used — it causes "no speech" on some OEM builds
            // Bias Google STT toward workspace vocabulary (API 33+; ignored by recognizers that
            // don't support it). Mishears that still get through are fixed on the bridge by
            // scripts/voice/stt-corrections.json, which needs no APK rebuild.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList((SttVocabulary.terms(app.wakelark.settings.AssistantName.current, app.wakelark.settings.SettingsManager.getInstance(context).getWakePhrase()) + extraHints).distinct()))
            }
        }
        
        // Ensure recognizer is in a clean state before starting
        try {
            recognizer?.cancel()
        } catch (_: Exception) {
        }
        
        try {
            clearSessionWatchdogs()
            clearCustomVad()
            sessionActive = true
            finalResultDelivered = false
            lastPartialText = null
            firstPartialLogged = false
            readySinceStart = false
            speechStartedAt = 0L
            speechBegins = 0
            firstWordsAt = 0L; lastWordsAt = 0L; lastBeginAt = 0L; wordRuns = 0; endedSinceWords = false
            lastErrorCode = 0
            lastEndpoint = ""
            earlyPromoteRemainingMs = 0L
            // A start that is not our own network retry begins a new request.
            if (!internalRetry) { netRetryAttempt = 0; netFirstErrorAt = 0L; preferOffline = false; clientRetryAttempt = 0 }
            internalRetry = false
            bankedSegments.setLength(0)
            sttListenEpoch = SystemClock.elapsedRealtime()
            recognizer?.startListening(intent)
            _state.value = State.Listening
            AppLogger.i(TAG, "STT trace[$sttListenEpoch] startListening owner=$recognizerOwner silenceTimeout=${silenceTimeoutSeconds}s")
            val hardTimeout = Runnable {
                if (!sessionActive || finalResultDelivered) return@Runnable
                AppLogger.w(TAG, "STT trace[$sttListenEpoch] sessionHardTimeout — blank fallback")
                endpoint("hard-timeout")
                finishWithLastPartial()
            }
            sessionHardTimeoutRunnable = hardTimeout
            mainHandler.postDelayed(hardTimeout, SESSION_HARD_TIMEOUT_MS)
            // --- Item 2: Custom VAD activation after minimum utterance length ---
            // After EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS (15000ms), custom VAD takes over
            // from the OEM VAD to prevent premature cutoff on long sentences.
            val listenEpoch = sttListenEpoch
            val activateVad = Runnable {
                customVadActivateRunnable = null
                if (!sessionActive || finalResultDelivered || sttListenEpoch != listenEpoch) return@Runnable
                customVadActive = true
                lastSpeechRmsTime = System.currentTimeMillis() // optimistically assume speech is ongoing
                AppLogger.d(TAG, "Custom VAD activated — polling for silence (threshold=${SILENCE_THRESHOLD_DB}dB, window=${silenceTimeoutSeconds * 1000L}ms)")
                scheduleCustomVadPoll()
            }
            customVadActivateRunnable = activateVad
            mainHandler.postDelayed(activateVad, 15000L)
        } catch (e: Exception) {
            SpeechRecognizerGate.release(recognizerOwner)
            AppLogger.e(TAG, "startListening() failed for $recognizerOwner", e)
            _state.value = State.Error("Speech recognizer failed to start")
        }
    }

    fun stopListening() {
        clearSessionWatchdogs()
        clearCustomVad()
        // A start deferred by the recognizer cooldown must not fire after the stop: it took audio
        // focus and the headset with nobody listening.
        pendingStartRetry?.let {
            mainHandler.removeCallbacks(it)
            pendingStartRetry = null
        }
        cancelNetRetry()
        sessionActive = false
        finalResultDelivered = false
        lastPartialText = null
        recognizer?.stopListening()
        SpeechRecognizerGate.release(recognizerOwner)
        _state.value = State.Ready
        AppLogger.d(TAG, "Stopped listening")
    }

    fun shutdown() {
        cancelNetRetry()
        endSession()
        finalResultDelivered = false
        lastPartialText = null
        pendingStartRetry?.let {
            mainHandler.removeCallbacks(it)
            pendingStartRetry = null
        }
        recognizer?.destroy()
        recognizer = null
        SpeechRecognizerGate.release(recognizerOwner)
        _state.value = State.Idle
        AppLogger.d(TAG, "Shutdown")
    }

    /**
     * The phone's own default voice input (Settings, voice input) whenever there is one. Picking a
     * service from the installed list broke in v47: the launcher <queries> made every app's
     * recognition service visible, the list no longer came back empty, and the pick became another
     * assistant app's recognizer, which refuses outside callers (error 5 on every start, 2026-11-02).
     * Until then the list was always empty and the default was what ran.
     */
    private fun createRecognizer(): SpeechRecognizer? {
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            AppLogger.i(TAG, "Using the phone's default recognition service")
            return SpeechRecognizer.createSpeechRecognizer(context)
        }
        val service = resolveRecognitionService() ?: return null
        AppLogger.w(TAG, "No default recognition service, using ${service.flattenToShortString()}")
        return SpeechRecognizer.createSpeechRecognizer(context, service)
    }

    private fun resolveRecognitionService(): ComponentName? {
        val intent = Intent(RecognitionService.SERVICE_INTERFACE)
        val services = context.packageManager.queryIntentServices(intent, 0)
        if (services.isEmpty()) return null

        // Filter out non-functional services — TTS engine on Samsung/OEM, Bixby (requires Bixby account setup)
        val filtered = services.filter {
            val pkg = it.serviceInfo.packageName
            pkg != "com.google.android.tts" &&
            !pkg.contains("bixby", ignoreCase = true)
        }

        // Prefer Google services first (they are the actual speech recognition on Samsung), then any
        // speech/recognition service, then fallback to first available
        val preferred = filtered.firstOrNull {
            val pkg = it.serviceInfo.packageName.lowercase(Locale.US)
            pkg.contains("google")
        } ?: filtered.firstOrNull {
            val pkg = it.serviceInfo.packageName.lowercase(Locale.US)
            pkg.contains("speech") || pkg.contains("recognition")
        } ?: filtered.firstOrNull()

        return preferred?.let {
            ComponentName(it.serviceInfo.packageName, it.serviceInfo.name)
        }
    }

    private fun resetRecognizer() {
        recognizerReady = false
        clearSessionWatchdogs()
        sessionActive = false
        SpeechRecognizerGate.release(recognizerOwner)
        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = createRecognizer()?.apply {
            setRecognitionListener(this@AndroidSttEngine)
        }
        // Mark ready if recognizer was created successfully — mirrors init() behavior.
        // Without this, recognizerReady stays false after any reset (e.g. refreshRuntimeSettings →
        // reloadRecognizer → resetRecognizer), causing startListening() to bail out early and
        // leaving STT permanently stuck (Bug 1: wake fires + chime plays, STT never triggers).
        if (recognizer != null) {
            recognizerReady = true
        }
    }

    // --- Item 2: Custom VAD helpers ---
    /** Schedule the next custom VAD silence poll. Called recursively until session ends. */
    private fun scheduleCustomVadPoll() {
        if (!sessionActive || finalResultDelivered) return
        customVadRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            if (!sessionActive || finalResultDelivered) return@Runnable
            if (!customVadActive) return@Runnable
            val silenceMs = System.currentTimeMillis() - lastSpeechRmsTime
            val silenceWindowMs = silenceTimeoutSeconds * 1000L
            if (silenceMs > silenceWindowMs) {
                AppLogger.i(TAG, "Custom VAD silence cutoff — ${silenceMs}ms of silence after speech minimum — finishing with the last partial")
                endpoint("vad")
                // A plain stop would clear the watchdogs and wait for a final Google rarely sends.
                finishWithLastPartial()
                return@Runnable
            }
            // Still in silence window — poll again
            scheduleCustomVadPoll()
        }
        customVadRunnable = runnable
        mainHandler.postDelayed(runnable, CUSTOM_VAD_POLL_INTERVAL_MS)
    }

    /** Clear all custom VAD state and pending callbacks. */
    private fun clearCustomVad() {
        customVadActivateRunnable?.let { mainHandler.removeCallbacks(it) }
        customVadActivateRunnable = null
        customVadRunnable?.let { mainHandler.removeCallbacks(it) }
        customVadRunnable = null
        customVadActive = false
        lastSpeechRmsTime = 0L
    }

    // --- RecognitionListener ---

    override fun onReadyForSpeech(params: Bundle?) {
        recognizerReady = true
        readySinceStart = true
        AppLogger.i(TAG, "STT trace[$sttListenEpoch] onReadyForSpeech")
        onReadyForSpeechCallback?.invoke()
    }

    override fun onBeginningOfSpeech() {
        speechBegins++
        if (speechStartedAt == 0L) speechStartedAt = SystemClock.elapsedRealtime()
        lastBeginAt = SystemClock.elapsedRealtime()
        onSpeechBeginCallback?.invoke()
        AppLogger.d(TAG, "Speech started")
        // onEndOfSpeech set Ready at the last pause; he is talking again. Left at Ready, the
        // stuck-listen guard read the session as idle and ended it 20 s into a long sentence
        // with the error tone, dropping what he said.
        if (sessionActive && !finalResultDelivered) _state.value = State.Listening
        pushBackFinalFallback("speech resumed")
    }

    /**
     * Google fires onEndOfSpeech at every short pause and then onBeginningOfSpeech when
     * the speaker carries on, but the blank fallback armed by the first end kept counting and
     * cut them off mid-sentence 1.8 s later (2026-10-24 15:06:25, 15:12:35: every lost
     * sentence was exactly 1.8 s after a mid-sentence "Speech ended"). New speech restarts
     * the grace from now instead of cancelling it, so the session still always ends.
     */
    private fun pushBackFinalFallback(why: String) {
        val pending = finalResultFallbackRunnable ?: return
        if (!sessionActive || finalResultDelivered) return
        mainHandler.removeCallbacks(pending)
        val delay = fallbackDelay()
        mainHandler.postDelayed(pending, delay)
        AppLogger.d(TAG, "STT trace[$sttListenEpoch] final fallback pushed back ($why, ${delay}ms)")
    }

    private fun fullFallbackDelay(): Long =
        EndpointPolicy.fallbackDelayMs(SystemClock.elapsedRealtime(), lastWordsAt, lastBeginAt, currentGraceMs())

    /**
     * The early promote assumes Google is deaf after its "speech ended". When speech started again after the last words, it
     * is listening, and promoting 0.7 s later sent half a sentence (2026-11-17 18:02:14, 18:03:47: "...it's really"). Then
     * the full wait runs, which already allows a restart's words to arrive (EndpointPolicy.RESUME_LAG_MS).
     */
    private fun speechResumedSinceWords() = lastWordsAt != 0L && lastBeginAt > lastWordsAt

    private fun fallbackDelay(): Long = EndpointPolicy.fallbackWaitMs(
        fullFallbackDelay(), currentGraceMs() > shortGraceMs, !lastPartialText.isNullOrBlank() && !speechResumedSinceWords())

    override fun onRmsChanged(rmsdB: Float) {
        onRmsChanged?.invoke(rmsdB)
        // --- Item 2: Custom VAD — track last speech time ---
        // RMS values above threshold = speech detected; reset the silence timer.
        // The polling runnable (scheduleCustomVadPoll) will fire stopListening() if
        // silence persists beyond silenceTimeoutSeconds after the minimum utterance length.
        if (rmsdB >= SILENCE_THRESHOLD_DB) {
            lastSpeechRmsTime = System.currentTimeMillis()
        }
    }

    override fun onBufferReceived(buffer: ByteArray?) {}

    override fun onEndOfSpeech() {
        AppLogger.d(TAG, "Speech ended")
        _state.value = State.Ready
        endedSinceWords = true
        if (!sessionActive || finalResultDelivered) return
        finalResultFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        val grace = fallbackDelay()
        val fallback = Runnable {
            if (!sessionActive || finalResultDelivered) return@Runnable
            AppLogger.w(TAG, "STT trace[$sttListenEpoch] speechEnded no final — blank fallback")
            val g = currentGraceMs()
            endpoint(if (g > shortGraceMs) "answer-pause" else "pause", " grace=${g}ms")
            // Cut short at PROMOTE_WAIT_MS: the rest of the pause is listened on by VoiceService, not spent deaf.
            val left = if (g > shortGraceMs && !lastPartialText.isNullOrBlank()) EndpointPolicy.remainingAfterPromoteMs(fullFallbackDelay()) else 0L
            if (left > 0) AppLogger.i(TAG, "STT trace[$sttListenEpoch] no final ${EndpointPolicy.PROMOTE_WAIT_MS}ms after speech end — promoting partial, ${left}ms of the pause left to listen on")
            earlyPromoteRemainingMs = left
            finishWithLastPartial()
        }
        finalResultFallbackRunnable = fallback
        mainHandler.postDelayed(fallback, grace)
    }

    /**
     * What each recognizer error does, checked in this order:
     *  - Network errors that SttRetryPolicy handles: the words heard so far are delivered, or the listen is
     *    retried (possibly offline), or the normal failure path below runs once it gives up.
     *  - The recognizer's own errors inside an open session: retried through RecognizerRetry, with a rebuild
     *    for the codes it handles. A "no speech" right after the app's own action is a re-listen.
     *  - A client error within 1.5 s of a delivered result is ignored, and the recognizer is kept.
     *  - Client error, busy and 11 (service disconnected): the recognizer is rebuilt and stays ready. A blank
     *    result ends the listen if it had been ready, else onStartFailedCallback lets the caller retry the start.
     *  - No match and speech timeout: a blank result. The caller decides whether to re-listen or end.
     *  - Anything else (audio, permission, server): the Error state and a blank result, which ends the turn.
     */
    override fun onError(error: Int) {
        val msg = when (error) {
            SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
            SpeechRecognizer.ERROR_CLIENT -> "Recognizer client error — retrying"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required"
            SpeechRecognizer.ERROR_NETWORK -> "Network error — check your connection"
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network timeout"
            SpeechRecognizer.ERROR_NO_MATCH -> "No speech detected"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognition service busy — try again"
            SpeechRecognizer.ERROR_SERVER -> "Server error"
            11 -> "Speech service disconnected"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Speech timeout — try again"
            else -> "Unknown error: $error"
        }
        AppLogger.e(TAG, "STT trace[$sttListenEpoch] onError code=$error msg=$msg")
        val sessionWasOpen = sessionActive
        val postResultClientError = error == SpeechRecognizer.ERROR_CLIENT && SystemClock.elapsedRealtime() - lastResultAt < 1500L
        if (sessionActive) lastErrorCode = error
        if (sessionActive) endpoint(if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) "no-speech" else "error", " code=$error")
        endSession()
        // Words heard before a network error are kept (SttRetryPolicy), not thrown away with the session.
        val heardBeforeError = heardSoFar()
        lastPartialText = null
        SpeechRecognizerGate.release(recognizerOwner)
        if (sessionWasOpen && SttRetryPolicy.handles(error)) {
            val now = SystemClock.elapsedRealtime()
            if (netRetryAttempt == 0) netFirstErrorAt = now
            when (val act = SttRetryPolicy.next(error, heardBeforeError, netRetryAttempt, now - netFirstErrorAt)) {
                is SttRetryPolicy.Action.DeliverPartial -> {
                    AppLogger.w(TAG, "STT trace[$sttListenEpoch] network error $error — keeping the words heard: '${act.text.take(60)}'")
                    netRetryAttempt = 0
                    bankedSegments.setLength(0)
                    finalResultDelivered = true
                    _state.value = State.Ready
                    deliverResult(act.text)
                    return
                }
                is SttRetryPolicy.Action.Retry -> {
                    netRetryAttempt++
                    AppLogger.w(TAG, "STT trace[$sttListenEpoch] network error $error — listening again in ${act.delayMs}ms (offline=${act.offline}, attempt $netRetryAttempt)")
                    if (act.offline) preferOffline = true
                    scheduleRetry(act.delayMs)
                    return
                }
                else -> { netRetryAttempt = 0; preferOffline = false }  // gave up: the normal failure path below
            }
        }

        // The recognizer's own errors inside a conversation: listen again (1 s, then 5 s) before giving up, and a "no speech"
        // right after the app's own action is a re-listen, not an end.
        if (sessionWasOpen && !postResultClientError) {
            when (val act = RecognizerRetry.next(error, clientRetryAttempt, sinceOwnActionMs())) {
                is RecognizerRetry.Action.Retry -> {
                    AppLogger.w(TAG, "STT trace[$sttListenEpoch] ${RecognizerRetry.logLine(error, clientRetryAttempt, act.delayMs)}")
                    clientRetryAttempt++
                    if (RecognizerRetry.handles(error)) { needsReload = true; resetRecognizer() }
                    _state.value = State.Ready
                    scheduleRetry(act.delayMs)
                    return
                }
                else -> Unit
            }
        }
        if (postResultClientError) {
            // Benign: Google reports a client error right after every delivered result.
            // Rebuilding here destroyed a healthy recognizer after every turn.
            AppLogger.d(TAG, "STT trace[$sttListenEpoch] post-result client error ignored — recognizer kept")
            _state.value = State.Ready
            return
        }
        when (error) {
            SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_RECOGNIZER_BUSY, 11 -> {
                needsReload = true
                // Recoverable — reset recognizer and stay ready
                resetRecognizer()
                _state.value = State.Ready
                if (SttErrorRecovery.deliverBlank(sessionWasOpen, readySinceStart)) deliverResult("") else if (!readySinceStart) onStartFailedCallback?.invoke()
                return
            }
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                // Timeout/no-match: reset to Ready and signal caller to return to wake word
                _state.value = State.Ready
                deliverResult("")
                return
            }
            else -> {
                // Network/server/audio errors: signal caller to return to wake word
                _state.value = State.Error(msg)
                deliverResult("")
            }
        }
    }

    override fun onResults(results: Bundle?) {
        if (sessionActive) endpoint("final")
        endSession()
        finalResultDelivered = true
        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        if (!matches.isNullOrEmpty()) {
            val text = matches[0]
            lastPartialText = null
            AppLogger.i(TAG, "Final Result: $text")
            deliverResult(text)
        } else {
            val partialFallback = lastPartialText?.takeIf { it.isNotBlank() }
            lastPartialText = null
            if (partialFallback != null) {
                AppLogger.w(TAG, "Results callback arrived empty — promoting last partial result: $partialFallback")
                deliverResult(partialFallback, promoted = true)
            } else {
            AppLogger.w(TAG, "Results callback arrived with no matches — treating as blank result")
            deliverResult("")
            }
        }
        SpeechRecognizerGate.release(recognizerOwner)
        _state.value = State.Ready
    }

    override fun onPartialResults(partialResults: Bundle?) {
        val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        if (!matches.isNullOrEmpty()) {
            if (!firstPartialLogged) {
                firstPartialLogged = true
                AppLogger.i(TAG, "STT trace[$sttListenEpoch] firstPartial='${matches[0].take(48)}'")
            } else {
                AppLogger.d(TAG, "Partial: ${matches[0]}")
            }
            val prev = lastPartialText?.trim().orEmpty()
            if (matches[0].isNotBlank() && SttSegments.startsNew(prev, matches[0])) bank(prev, "new segment")
            if (matches[0].isNotBlank() && matches[0].trim() != prev) {
                val now = SystemClock.elapsedRealtime()
                if (firstWordsAt == 0L) { firstWordsAt = now; wordRuns = 1 } else if (endedSinceWords) wordRuns++
                endedSinceWords = false
                lastWordsAt = now
                pushBackFinalFallback("new words")
                if (sessionActive && !finalResultDelivered) _state.value = State.Listening
            }
            if (prev.isNotEmpty() && matches[0].isBlank()) bank(prev, "partials reset")
            lastPartialText = matches[0]
            onPartialText?.invoke(matches[0])
        }
    }

    private fun bank(prev: String, why: String) {
        if (bankedSegments.isNotEmpty()) bankedSegments.append(' ')
        bankedSegments.append(prev)
        AppLogger.i(TAG, "STT trace[$sttListenEpoch] $why — banked segment: '$prev'")
    }

    override fun onEvent(eventType: Int, params: Bundle?) {}

    /** Ends the session, sending the last partial if any, else a blank result. */
    private fun finishWithLastPartial() {
        endSession()
        finalResultDelivered = true
        val partialFallback = lastPartialText?.takeIf { it.isNotBlank() }
        lastPartialText = null
        try {
            recognizer?.cancel()
        } catch (_: Exception) {
        }
        SpeechRecognizerGate.release(recognizerOwner)
        _state.value = State.Ready
        if (partialFallback != null) {
            AppLogger.w(TAG, "STT trace[$sttListenEpoch] promotePartialAfterBlank: $partialFallback")
            deliverResult(partialFallback)
        } else {
            AppLogger.w(TAG, "STT trace[$sttListenEpoch] no partial to send — empty result")
            deliverResult("")
        }
    }

    /** Ends the live session: pending fallbacks and the VAD are cleared and the session marked closed. */
    private fun endSession() {
        clearSessionWatchdogs()
        clearCustomVad()
        sessionActive = false
    }

    private fun clearSessionWatchdogs() {
        finalResultFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        finalResultFallbackRunnable = null
        sessionHardTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        sessionHardTimeoutRunnable = null
    }
}

/**
 * Google's partials start a new segment without a blank partial in between: on 2026-11-12 12:54:10
 * "Did you hear my last response" was followed by "It takes you a long time now to", then "Uh stop
 * listening and start thinking", then "But I didn't make any changes...", and only the last one was
 * sent. A partial is a new segment when it is shorter than the last one and does not start with its
 * first word; a revision ("Can you ad" to "Can you adjust") keeps the first word.
 */
internal object SttSegments {
    private fun words(s: String) = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    fun startsNew(prev: String, next: String): Boolean {
        val p = words(prev); val n = words(next)
        if (p.isEmpty() || n.isEmpty()) return false
        return n.size < p.size && !n[0].equals(p[0], ignoreCase = true)
    }

    /**
     * The result with the [banked] earlier segments in front. Not when Google's final already holds them, and not
     * when [text] and [banked] are each a whole media command: a command said again after a misheard one replaces it
     * (2026-11-26 18:10: "play music" + "stop playing music" ran as Play). A sentence cut by a partial reset is
     * never a whole command, so it still joins, and so does a sentence followed by a command ("tell Alex thanks" + "goodbye").
     */
    fun join(banked: String, text: String): String {
        val b = banked.trim()
        if (b.isEmpty() || text.trim().startsWith(b, ignoreCase = true)) return text
        if (app.wakelark.media.MediaCommand.parse(text) != null && app.wakelark.media.MediaCommand.parse(b) != null) return text.trim()
        return "$b ${text.trim()}".trim()
    }
}

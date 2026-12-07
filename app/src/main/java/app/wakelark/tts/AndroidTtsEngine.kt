package app.wakelark.tts

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.speech.tts.UtteranceProgressListener
import app.wakelark.util.AppLogger
import app.wakelark.audio.HeadphoneDetector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.*
import kotlin.text.Regex

/**
 * Speaks through android.speech.tts.TextToSpeech, preferring Google's TTS engine when installed
 * (preferredEnginePackage), else the system default.
 */
class AndroidTtsEngine(
    private val context: Context,
    private val headphoneDetector: HeadphoneDetector? = null,
    private val settingsManager: app.wakelark.settings.SettingsManager? = null
) {
    sealed class State {
        object Idle : State()
        object Initializing : State()
        object Ready : State()
        object Speaking : State()
        data class Error(val msg: String) : State()
    }

    companion object {
        private const val TAG = "AndroidTtsEngine"
        private const val GOOGLE_TTS_PACKAGE = "com.google.android.tts"
        /** Silence between the pieces of a text announcement: sender, message, question. */
        private const val PIECE_PAUSE_MS = 700L
        /** Silence between the sentences of a streamed reply. */
        private const val SENTENCE_GAP_MS = 300L

        private fun isDefaultCandidate(it: Voice) =
            app.wakelark.stt.SpeechLocale.voiceMatches(it.locale.language, it.locale.country) &&
                !it.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)

        /**
         * The voice used when none is picked in Settings: the best installed offline voice in the phone's
         * language. Settings names it on the Voice row, so both ask this one function.
         */
        fun bestDefault(voices: Collection<Voice>): Voice? =
            voices.filter { isDefaultCandidate(it) && !it.isNetworkConnectionRequired }
                .maxWithOrNull(compareBy({ it.quality }, { -it.latency }))

        fun displayVoiceName(voice: Voice): String {
            return "${voice.locale.displayName} - ${voice.name}"
        }

        fun preferredEnginePackage(context: Context): String? {
            return if (isPackageInstalled(context, GOOGLE_TTS_PACKAGE)) GOOGLE_TTS_PACKAGE else null
        }

        fun engineLabel(context: Context, packageName: String?): String {
            if (packageName.isNullOrBlank()) return "System default"
            return try {
                val appInfo = context.packageManager.getApplicationInfo(packageName, 0)
                val label = context.packageManager.getApplicationLabel(appInfo).toString()
                "$label ($packageName)"
            } catch (_: Exception) {
                packageName
            }
        }

        private fun isPackageInstalled(context: Context, packageName: String): Boolean {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.packageManager.getPackageInfo(
                        packageName,
                        PackageManager.PackageInfoFlags.of(0)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.getPackageInfo(packageName, 0)
                }
                true
            } catch (_: Exception) {
                false
            }
        }

        /**
         * Runs the Custom Rules pipeline (ttsSanitizeText in SpeechSanitizer.kt) without a TTS instance,
         * so preview screens can show what would be spoken.
         */
        fun sanitizeForTts(text: String, use24h: Boolean = false): String = ttsSanitizeText(text, use24h)
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private var tts: TextToSpeech? = null
    private var audioManager: AudioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var audioDeviceCallback: android.media.AudioDeviceCallback? = null

    private var isAvailable: Boolean = false
    private var speechRate: Float = 1.0f
    private var pitch: Float = 1.0f
    private var preferredVoiceName: String = ""
    private var pendingSpeakText: String? = null
    /** [pendingSpeakText] was a [speakPrivate] text: its content stays out of the log when it is flushed. */
    private var pendingSpeakPrivate = false

    /** Which utterance ends the reply; onSpeakingDone fires only after THAT one completes (UtteranceTracker). */
    private val tracker = UtteranceTracker()
    private val completionLock = Any()
    private var queuedSeq = 0
    /** Streamed sentences not yet finished, in order, so an interrupted reply can resume. */
    private val unfinished = LinkedHashMap<String, String>()

    private fun currentMode(): Int = settingsManager?.getTtsSubstitutionMode() ?: app.wakelark.settings.SettingsManager.TTS_MODE_NONE

    /** What is actually said for [text] in [mode]: links dropped, then the mode's rewrite. The one copy of the switch, so [wouldSpeak] cannot drift from [speak] and [speakQueued]. */
    private fun spokenForm(text: String, mode: Int = currentMode()): String {
        val bare = stripUrls(text)
        return when (mode) {
            app.wakelark.settings.SettingsManager.TTS_MODE_CUSTOM_RULES -> ttsSanitizeText(bare, settingsManager?.is24Hour() ?: false)
            app.wakelark.settings.SettingsManager.TTS_MODE_SPEECH_MARKDOWN -> SpeechMarkdownConverter.convert(bare)
            else -> bare
        }
    }

    private fun modeLabel(mode: Int): String = when (mode) {
        app.wakelark.settings.SettingsManager.TTS_MODE_NONE -> "raw"
        app.wakelark.settings.SettingsManager.TTS_MODE_CUSTOM_RULES -> "custom-rules"
        app.wakelark.settings.SettingsManager.TTS_MODE_SPEECH_MARKDOWN -> "speechmarkdown"
        else -> "unknown"
    }

    /** Whether [speakQueued] would speak this sentence or skip it as empty (links only, symbols only). */
    fun wouldSpeak(text: String): Boolean = spokenForm(text).isNotBlank()

    /** The streamed sentences not finished yet, the one playing first. Call before [stop]. */
    fun unspoken(): List<String> = synchronized(completionLock) { unfinished.values.toList() }

    /** elapsedRealtime when the current utterance started playing; 0 before any. */
    @Volatile private var utteranceStartedAt = 0L

    /** How long the utterance playing now has been playing, so "go back 30 seconds" counts from the word it was said over. */
    fun playingForMs(): Long = utteranceStartedAt.let { if (it == 0L) 0L else android.os.SystemClock.elapsedRealtime() - it }

    /**
     * Call once the stream has ended: arms the last queued sentence as final, or fires onSpeakingDone
     * now if it already finished. Without this a streamed reply never reports done.
     */
    fun markStreamComplete() {
        val fireNow = synchronized(completionLock) { tracker.markStreamComplete() }
        if (fireNow) onSpeakingDone?.invoke()
    }

    var onSpeakingDone: (() -> Unit)? = null

    /**
     * The last [speak] played to its end: false while it plays, after [stop] (a barge-in) and
     * after an error in any of its pieces. Read in onSpeakingDone, which fires in all three
     * cases. A message is reported to the server as announced or read only when this is true
     * (review 2026-10-29: it was reported before it was spoken, so a cut-off read-out still
     * counted as "read aloud").
     */
    @Volatile var lastSpeakCompleted = false
        private set
    @Volatile private var speakFailed = false

    // Rule D: arrow sequences (applied first, as units)
    // Rule A: phonetic equivalents
    // Rule B: replace with space
    // Rule C: remove entirely
    // Rule E: a lone dot between spaces (applied last)
    private val sanitizeForTts: (String) -> String = { input ->
        ttsSanitizeText(input, settingsManager?.is24Hour() ?: false)
    }

    fun setSpeechRate(rate: Float) {
        speechRate = rate
        if (tts == null || !isAvailable) {
            AppLogger.w(TAG, "setSpeechRate($rate) called before TTS is ready — value will be applied on init")
        } else {
            tts?.setSpeechRate(rate)
        }
        AppLogger.d(TAG, "Speech rate set to $rate")
    }

    fun setPitch(p: Float) {
        pitch = p
        if (tts == null || !isAvailable) {
            AppLogger.w(TAG, "setPitch($p) called before TTS is ready — value will be applied on init")
        } else {
            tts?.setPitch(p)
        }
        AppLogger.d(TAG, "Pitch set to $p")
    }

    fun setPreferredVoiceName(voiceName: String) {
        preferredVoiceName = voiceName
        if (tts == null || !isAvailable) {
            AppLogger.w(TAG, "setPreferredVoiceName($voiceName) called before TTS is ready — value will be applied on init")
        } else {
            tts?.let { applyPreferredVoice(it) }
        }
        AppLogger.d(TAG, "Preferred voice set to ${voiceName.ifBlank { "system default" }}")
    }

    fun init() {
        _state.value = State.Initializing
        isAvailable = false
        val requestedEnginePackage = preferredEnginePackage(context)
        AppLogger.i(
            TAG,
            "Initializing Android TTS... requestedEngine=${engineLabel(context, requestedEnginePackage)}"
        )

        val onInit = TextToSpeech.OnInitListener { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.let { engine ->
                    engine.setSpeechRate(speechRate)
                    engine.setPitch(pitch)

                    // The phone's language (SpeechLocale), en-US when it has no voice for it.
                    var result = engine.setLanguage(app.wakelark.stt.SpeechLocale.resolve())
                    if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                        AppLogger.w(TAG, "No voice for the phone's language, using ${app.wakelark.stt.SpeechLocale.FALLBACK}")
                        result = engine.setLanguage(app.wakelark.stt.SpeechLocale.FALLBACK)
                    }
                    if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                        val err = "Language not supported: $result — TTS unavailable"
                        _state.value = State.Error(err)
                        AppLogger.e(TAG, err)
                        isAvailable = false
                        return@OnInitListener
                    }
                    applyPreferredVoice(engine)
                    isAvailable = true

                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            utteranceStartedAt = android.os.SystemClock.elapsedRealtime()
                            selfWake.started(utteranceId?.let { spokenTexts[it] }.orEmpty(), wakePhrase(), System.currentTimeMillis())
                            _state.value = State.Speaking
                            AppLogger.i(TAG, "Utterance started: $utteranceId")
                        }

                        override fun onDone(utteranceId: String?) {
                            selfWake.ended(System.currentTimeMillis()); utteranceId?.let { spokenTexts.remove(it) }
                            _state.value = State.Ready
                            AppLogger.d(TAG, "Utterance done: $utteranceId")
                            val fire = synchronized(completionLock) {
                                utteranceStartedAt = 0L
                                if (utteranceId != null) unfinished.remove(utteranceId)
                                tracker.completed(utteranceId)
                            }
                            if (fire) {
                                lastSpeakCompleted = !speakFailed
                                onSpeakingDone?.invoke()
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) = onError(utteranceId, -1)

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            selfWake.ended(System.currentTimeMillis())
                            val err = if (errorCode == -1) "TTS error" else "TTS error code $errorCode"
                            _state.value = State.Error(err)
                            AppLogger.e(TAG, "TTS error: $utteranceId" + if (errorCode == -1) "" else " code $errorCode")
                            speakFailed = true
                            lastSpeakCompleted = false
                            val fire = synchronized(completionLock) { utteranceStartedAt = 0L; tracker.failed(utteranceId) }
                            if (fire) onSpeakingDone?.invoke()
                        }
                    })
                    _state.value = State.Ready
                    val installedEngines = engine.engines.joinToString { it.name }
                    AppLogger.i(
                        TAG,
                        "Android TTS ready: defaultEngine=${engine.defaultEngine}, installedEngines=[$installedEngines]"
                    )

                    registerAudioDeviceCallback()

                    pendingSpeakText?.let { queuedText ->
                        pendingSpeakText = null
                        AppLogger.i(TAG, "Flushing queued TTS utterance after init")
                        if (pendingSpeakPrivate) speakPrivate(queuedText) else speak(queuedText)
                    }
                }
            } else {
                val err = "TTS init failed: status $status"
                _state.value = State.Error(err)
                AppLogger.e(TAG, err)
                isAvailable = false
            }
        }
        tts = if (requestedEnginePackage != null) {
            TextToSpeech(context, onInit, requestedEnginePackage)
        } else {
            TextToSpeech(context, onInit)
        }
    }

    private fun applyPreferredVoice(engine: TextToSpeech) {
        val desired = preferredVoiceName.trim()
        if (desired.isBlank() || desired == "System Default") {
            applyBestDefaultVoice(engine)
            return
        }

        val voice = engine.voices
            ?.firstOrNull { displayVoiceName(it) == desired }
            ?: return

        val result = engine.setVoice(voice)
        AppLogger.d(TAG, "Applied TTS voice ${voice.name} result=$result")
    }

    /**
     * The engine default sounded robotic in testing. With no voice picked in
     * Settings, use the highest-quality installed voice in the phone's language (en-US by default) that works offline (a
     * network voice adds a round trip per sentence and fails on a weak jobsite signal).
     * The candidates are logged so the diag upload shows what this phone offers.
     */
    private fun applyBestDefaultVoice(engine: TextToSpeech) {
        val candidates = engine.voices.orEmpty().filter { isDefaultCandidate(it) }
        AppLogger.i(TAG, "${app.wakelark.stt.SpeechLocale.tag()} voices: " + candidates.sortedByDescending { it.quality }
            .joinToString { "${it.name}(q=${it.quality},net=${it.isNetworkConnectionRequired})" })
        val best = bestDefault(engine.voices.orEmpty()) ?: return
        val result = engine.setVoice(best)
        AppLogger.i(TAG, "Default voice -> ${best.name} q=${best.quality} result=$result")
    }

    /**
     * The audio output went away mid-reply (earbuds or car dropped). The service holds the rest of
     * the reply and ends the conversation; without this the stop looked like a normal end, the mic
     * opened and the next sentences played from the phone speaker. Unset: the old
     * behaviour, a plain [stop].
     */
    var onOutputLost: (() -> Unit)? = null

    /**
     * The one call guard: true while a call is live. Every spoken path
     * passes [speak] or [speakQueued], so nothing is said into a call; [onBlockedByCall] gets what was refused
     * (and whether it was a streamed reply sentence) so the service can hold it.
     */
    @Volatile var callGuard: (() -> Boolean)? = null
    @Volatile var onBlockedByCall: ((String, Boolean) -> Unit)? = null

    private fun blockedByCall(text: String, queued: Boolean): Boolean {
        if (callGuard?.invoke() != true) return false
        AppLogger.i(TAG, "Call in progress: not speaking (${text.length} chars)")
        onBlockedByCall?.invoke(text, queued)
        return true
    }

    /** The output is gone (headset taken out, link lost): same handling as a removed device, voice silenced without a "done". */
    fun outputGone(why: String) {
        if (_state.value !is State.Speaking) return
        AppLogger.i(TAG, "Output gone ($why) — stopping TTS")
        val lost = onOutputLost
        if (lost == null) { stop(); return }
        try { lost() } finally { silenceAfterLoss() }
    }

    /** Set when the engine refused a speak(): the client may be unbound, so [rebindIfNeeded] starts it again. */
    @Volatile private var rejectedSpeak = false

    private fun registerAudioDeviceCallback() {
        // One callback per instance: init() runs again after a rebind and used to stack a second one.
        if (audioDeviceCallback != null) return
        audioDeviceCallback = object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(devices: Array<out AudioDeviceInfo>) {
                // The service reads unspoken() first, then the voice is silenced without a "done".
                outputGone("device removed: ${devices.joinToString { "${it.type}:${it.productName}" }}")
            }
        }
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, Handler(Looper.getMainLooper()))
    }

    private fun silenceAfterLoss() {
        lastSpeakCompleted = false
        utteranceStartedAt = 0L
        synchronized(completionLock) { unfinished.clear(); tracker.reset() }
        try { tts?.stop() } catch (_: Exception) { }
        _state.value = State.Ready
    }

    /**
     * A speak() came back with ERROR: take the utterance out of the bookkeeping (the end of the
     * reply must not wait for it) and report the engine as failed so the service ends the turn.
     */
    private fun speakRejected(id: String, wasQueued: Boolean) {
        AppLogger.e(TAG, "TTS refused utterance $id — engine may be unbound")
        rejectedSpeak = true
        speakFailed = true
        lastSpeakCompleted = false
        synchronized(completionLock) {
            unfinished.remove(id)
            if (wasQueued) tracker.rejected(id, unfinished.keys.lastOrNull())
        }
        _state.value = State.Error("TTS refused to speak")
    }

    /** After a refused speak(): shut the client down and start it again. True when it did. */
    fun rebindIfNeeded(): Boolean {
        if (!rejectedSpeak) return false
        rejectedSpeak = false
        AppLogger.w(TAG, "Re-initialising the TTS client after a refused speak()")
        shutdown()
        init()
        return true
    }

    /**
     * What each utterance says, by id, so the wake listener can tell the assistant saying the wake phrase from the user
     * saying it ([SelfWakeGuard], v54). Dropped when the utterance ends.
     */
    private val spokenTexts = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** The last line handed to the engine, as written: whether a reply asked a question (KeepListening.asksQuestion). */
    @Volatile var lastLine: String = ""
        private set
    val selfWake = app.wakelark.wakeword.SelfWakeGuard()
    /** The wake phrase in force, set by the service. */
    @Volatile var wakePhrase: () -> String = { "Hey Isaac" }

    /** Set for one speak(): message content (texts) must not reach the uploaded debug log. */
    @Volatile private var privateNext = false

    fun speakPrivate(text: String) {
        privateNext = true
        try { speak(text) } finally { privateNext = false }
    }

    fun speak(text: String) {
        if (blockedByCall(text, queued = false)) return
        lastSpeakCompleted = false
        speakFailed = false
        if (!isAvailable) {
            pendingSpeakText = text
            pendingSpeakPrivate = privateNext
            AppLogger.w(TAG, "Speak called but TTS not available — queued until init completes")
            return
        }

        val mode = currentMode()
        // Pieces split by TextReplyFlow.PAUSE are queued with a silence between them.
        val pieces = text.split(app.wakelark.texts.TextReplyFlow.PAUSE).map { it.trim() }.filter { it.isNotEmpty() }
        val clean = spokenForm(pieces.firstOrNull() ?: text, mode)

        // Route to Bluetooth A2DP device if connected
        routeToBluetoothIfAvailable()

        val params = Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, app.wakelark.audio.ConversationAudio.playbackStream())
        }

        val utteranceId = "wakelark_${System.currentTimeMillis()}"
        val lastId = if (pieces.size > 1) "${utteranceId}_${pieces.size - 1}" else utteranceId
        synchronized(completionLock) { unfinished.clear(); tracker.reset(); tracker.setFinal(lastId) }
        spokenTexts.clear(); spokenTexts[utteranceId] = clean
        lastLine = pieces.lastOrNull() ?: text
        val result = tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, params, utteranceId) ?: TextToSpeech.ERROR
        if (result == TextToSpeech.ERROR) speakRejected(utteranceId, wasQueued = false)
        for (i in 1 until pieces.size) {
            tts?.playSilentUtterance(PIECE_PAUSE_MS, TextToSpeech.QUEUE_ADD, "${utteranceId}_p$i")
            spokenTexts["${utteranceId}_$i"] = pieces[i]
            val pr = tts?.speak(spokenForm(pieces[i], mode), TextToSpeech.QUEUE_ADD, params, "${utteranceId}_$i") ?: TextToSpeech.ERROR
            if (pr == TextToSpeech.ERROR) speakRejected("${utteranceId}_$i", wasQueued = false)
        }
        // Info, not debug (v0.75): the rig reads the reply from these lines, and a fresh install logs at Normal.
        AppLogger.i(
            TAG,
            "Speaking [${modeLabel(mode)}]: ${if (privateNext) "[private, ${clean.length} chars]" else app.wakelark.util.LogText.cut(clean, 60)}... (id=$utteranceId, result=$result, defaultEngine=${tts?.defaultEngine})"
        )
    }

    fun speakQueued(text: String) {
        if (blockedByCall(text, queued = true)) return
        if (!isAvailable) {
            // Before init the sentences of a stream are kept in order and spoken together once init completes.
            if (pendingSpeakText == null) pendingSpeakPrivate = false
            pendingSpeakText = joinPending(pendingSpeakText, text)
            AppLogger.w(TAG, "Queued speak called but TTS not available — kept until init completes")
            return
        }

        val mode = currentMode()
        val clean = spokenForm(text, mode)
        if (clean.isBlank()) {
            AppLogger.d(TAG, "Queued sentence was only a link — skipped")
            return
        }

        routeToBluetoothIfAvailable()

        val params = Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, app.wakelark.audio.ConversationAudio.playbackStream())
        }

        val utteranceId = "wakelark_q_${System.currentTimeMillis()}_${queuedSeq++}"
        // A short silence after a sentence still playing (v65): back to back they ran together, 4 ms apart (2026-11-17 17:59:26,
        // "repeat that as two different sentences please"). Not before the first sentence, so the reply starts as fast as before.
        val follows = synchronized(completionLock) { unfinished.isNotEmpty() }
        if (follows) tts?.playSilentUtterance(SENTENCE_GAP_MS, TextToSpeech.QUEUE_ADD, "${utteranceId}_gap")
        synchronized(completionLock) { tracker.queued(utteranceId); unfinished[utteranceId] = text }
        spokenTexts[utteranceId] = clean
        lastLine = text
        val result = tts?.speak(clean, TextToSpeech.QUEUE_ADD, params, utteranceId) ?: TextToSpeech.ERROR
        if (result == TextToSpeech.ERROR) speakRejected(utteranceId, wasQueued = true)
        // Info, not debug (v0.75): the rig reads the reply from these lines, and a fresh install logs at Normal.
        AppLogger.i(
            TAG,
            "Queued [${modeLabel(mode)}]: ${app.wakelark.util.LogText.cut(clean, 60)}... (id=$utteranceId, result=$result, defaultEngine=${tts?.defaultEngine})"
        )
    }

    /** Resolved once: stock engines have no public setPreferredDevice, and a failed lookup per sentence is costly. */
    private val setPreferredDeviceMethod: java.lang.reflect.Method? by lazy {
        try { TextToSpeech::class.java.getMethod("setPreferredDevice", AudioDeviceInfo::class.java) } catch (_: NoSuchMethodException) { null }
    }

    private fun routeToBluetoothIfAvailable() {
        // Not available on this TTS engine: Android routes the audio itself.
        val method = setPreferredDeviceMethod ?: return
        try {
            val devices = audioManager.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
            // While the conversation holds the SCO link, A2DP must not be preferred: routing
            // TTS to it forces the Buds back to media profile mid-conversation.
            val btDevice = if (app.wakelark.audio.ConversationAudio.holding) {
                devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            } else {
                devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            }
            if (btDevice != null) {
                AppLogger.d(TAG, "BT device found: ${btDevice.productName} type=${btDevice.type}")
                // Audio playback automatically routes to BT A2DP when connected —
                // Android's AudioManager handles this without any permission needed.
                // The setPreferredDevice approach requires checking TTS API availability at runtime.
                try {
                    val ttsEngine = tts
                    if (ttsEngine != null) {
                        val result = method.invoke(ttsEngine, btDevice) as Int
                        AppLogger.d(TAG, "TTS setPreferredDevice result=$result")
                    }
                } catch (e: Exception) {
                    AppLogger.e(TAG, "TTS BT routing error", e)
                }
            } else {
                AppLogger.d(TAG, "No BT device found — TTS uses default output")
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "Error routing TTS to BT device", e)
        }
    }

    fun stop() {
        lastSpeakCompleted = false
        utteranceStartedAt = 0L
        // Ids of the reply that was cut must not decide when the next one is done.
        synchronized(completionLock) { unfinished.clear(); tracker.reset() }
        tts?.stop()
        _state.value = State.Ready
        AppLogger.d(TAG, "Stopped speaking")
        onSpeakingDone?.invoke()
    }

    fun shutdown() {
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (e: Exception) {
            AppLogger.e(TAG, "TTS shutdown error", e)
        }
        tts = null
        _state.value = State.Idle
        isAvailable = false

        audioDeviceCallback?.let {
            try {
                audioManager.unregisterAudioDeviceCallback(it)
                AppLogger.d(TAG, "Audio device callback unregistered")
            } catch (e: Exception) { }
        }
        audioDeviceCallback = null
        AppLogger.d(TAG, "Shutdown")
    }
}


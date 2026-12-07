package app.wakelark.wakeword

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import app.wakelark.audio.SpeechRecognizerGate
import app.wakelark.util.AppLogger
import java.util.Locale

/**
 * Fallback wake listener: runs Android's SpeechRecognizer continuously and matches the wake
 * phrase in its text. Used when the on-device keyword model ([KwsWakeWordEngine]) is unavailable
 * or switched off.
 *
 * Holds the device's one speech recognizer for as long as it listens (see [SpeechRecognizerGate]),
 * so the speech-to-text engine cannot use it at the same time.
 *
 * It does not request offline recognition, so audio may leave the phone, depending on the
 * device's recognizer.
 */
class SpeechRecognizerWakeEngine(
    private val context: Context,
    private var wakePhrase: String = app.wakelark.settings.AssistantName.wakePhrase(app.wakelark.settings.AssistantName.current),
    private var sensitivity: Float = 0.65f
) : WakeWordEngine, RecognitionListener {

    companion object {
        private const val TAG = "SpeechRecognizerWakeEngine"
        private const val RESTART_DELAY_MS = 900L
        private const val RECOGNIZER_COOLDOWN_MS = 650L
        private const val OWNER = "wake_word"
        private const val ERROR_SERVER_DISCONNECTED = 11 // SpeechRecognizer.ERROR_SERVER_DISCONNECTED, API 31
    }

    override var isListening = false
        private set

    private val mainHandler = Handler(Looper.getMainLooper())

    private var recognizer: SpeechRecognizer? = null
    private var onDetected: (() -> Unit)? = null
    private var onFailure: ((String) -> Unit)? = null
    private var micGain: Float = 1.0f
    private var lastArmedAtMs = 0L

    /** Retained for Settings UI compatibility. SpeechRecognizer does not expose raw PCM buffers. */
    var onBufferReceived: ((ShortArray) -> Unit)? = null

    /** Real-time mic level from SpeechRecognizer RMS callbacks, in dB. */
    var onRmsChanged: ((Float) -> Unit)? = null

    private var restartDelayMs = RESTART_DELAY_MS

    private val restartRunnable = Runnable {
        if (!isListening) return@Runnable
        startRecognizerListening("restart")
    }

    fun setSensitivity(value: Float) {
        sensitivity = value.coerceIn(0f, 1f)
        AppLogger.d(TAG, "Sensitivity updated to $sensitivity (reserved for phrase matching tuning)")
    }

    fun setMicGain(value: Float) {
        micGain = value.coerceAtLeast(1.0f)
        AppLogger.d(TAG, "Mic gain updated to $micGain (visualization only)")
    }

    fun setWakePhrase(value: String) {
        wakePhrase = value.trim().ifBlank { app.wakelark.settings.AssistantName.wakePhrase(app.wakelark.settings.AssistantName.current) }
        AppLogger.i(TAG, "Wake phrase updated to '$wakePhrase'")
    }

    override fun startListening(onWakeWordDetected: () -> Unit, onError: (String) -> Unit) {
        if (isListening) return

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            onError("RECORD_AUDIO permission not granted")
            return
        }

        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onError("Speech recognition not available on this device")
            return
        }

        onDetected = onWakeWordDetected
        onFailure = onError
        isListening = true
        lastArmedAtMs = System.currentTimeMillis()
        restartDelayMs = RESTART_DELAY_MS

        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.post {
            resetRecognizer()
            startRecognizerListening("start")
        }
    }

    override fun stop() {
        stopInternal(clearCallbacks = true)
    }

    override fun release() {
        stopInternal(clearCallbacks = true)
    }

    override fun pauseForTts() {
        stopInternal(clearCallbacks = false)
        AppLogger.d(TAG, "Wake phrase listener paused for TTS")
    }

    override fun resumeFromTts() {
        AppLogger.d(TAG, "Wake phrase listener resumed after TTS")
    }

    override fun onReadyForSpeech(params: Bundle?) {
        AppLogger.d(TAG, "Wake recognizer ready for speech")
    }

    override fun onBeginningOfSpeech() {
        AppLogger.d(TAG, "Wake recognizer detected speech start")
    }

    override fun onRmsChanged(rmsdB: Float) {
        onRmsChanged?.invoke(rmsdB * micGain)
    }

    override fun onBufferReceived(buffer: ByteArray?) = Unit

    override fun onEndOfSpeech() {
        AppLogger.d(TAG, "Wake recognizer end of speech")
    }

    override fun onError(error: Int) {
        if (!isListening) return

        val message = when (error) {
            SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
            SpeechRecognizer.ERROR_CLIENT -> "Recognizer client error"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required"
            SpeechRecognizer.ERROR_NETWORK -> "Network error"
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network timeout"
            SpeechRecognizer.ERROR_NO_MATCH -> "No wake phrase match"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognition service busy"
            SpeechRecognizer.ERROR_SERVER -> "Speech service server error"
            ERROR_SERVER_DISCONNECTED -> "Speech service disconnected"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Speech timeout"
            else -> "Unknown speech recognition error: $error"
        }

        when (error) {
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                AppLogger.e(TAG, "Fatal wake phrase error: $message")
                failAndStop(message)
            }
            else -> {
                AppLogger.d(TAG, "Wake recognizer recoverable error: $message ($error)")
                scheduleRestart(
                    reason = "error:$error",
                    delayOverrideMs = when (error) {
                        SpeechRecognizer.ERROR_CLIENT,
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                        ERROR_SERVER_DISCONNECTED -> 1500L
                        else -> null
                    }
                )
            }
        }
    }

    override fun onResults(results: Bundle?) {
        if (!handleRecognitionResults(results, "final")) {
            scheduleRestart(reason = "final-no-match")
        }
    }

    override fun onPartialResults(partialResults: Bundle?) {
        handleRecognitionResults(partialResults, "partial")
    }

    override fun onEvent(eventType: Int, params: Bundle?) = Unit

    private fun startRecognizerListening(reason: String) {
        if (!isListening) return
        if (!SpeechRecognizerGate.tryAcquire(OWNER, RECOGNIZER_COOLDOWN_MS)) {
            val blockedReason = SpeechRecognizerGate.blockedReason(OWNER, RECOGNIZER_COOLDOWN_MS)
            AppLogger.d(TAG, "Wake recognizer start deferred ($reason) — $blockedReason")
            scheduleRestart(
                reason = "gate:$reason",
                delayOverrideMs = SpeechRecognizerGate.suggestedRetryDelayMs(RECOGNIZER_COOLDOWN_MS, RESTART_DELAY_MS)
            )
            return
        }

        val recognizer = recognizer ?: resetRecognizer() ?: run {
            SpeechRecognizerGate.release(OWNER)
            failAndStop("No speech recognition service is installed")
            return
        }

        try {
            recognizer.cancel()
        } catch (_: Exception) {
        }

        try {
            recognizer.startListening(buildRecognizerIntent())
            restartDelayMs = RESTART_DELAY_MS
            AppLogger.i(
                TAG,
                "Wake phrase listener armed via SpeechRecognizer ($reason, phrase='$wakePhrase', sensitivity=$sensitivity)"
            )
        } catch (e: Exception) {
            SpeechRecognizerGate.release(OWNER)
            AppLogger.e(TAG, "Wake phrase start error", e)
            scheduleRestart(reason = "start-exception", delayOverrideMs = 1500L)
        }
    }

    private fun buildRecognizerIntent(): Intent {
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US.toString())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1200L)
        }
    }

    private fun scheduleRestart(reason: String, delayOverrideMs: Long? = null) {
        mainHandler.removeCallbacks(restartRunnable)
        if (!isListening) return
        SpeechRecognizerGate.release(OWNER)
        restartDelayMs = delayOverrideMs ?: (restartDelayMs + 250L).coerceAtMost(2000L)
        AppLogger.d(TAG, "Scheduling wake recognizer restart in ${restartDelayMs}ms ($reason)")
        mainHandler.postDelayed(restartRunnable, restartDelayMs)
    }

    private fun handleRecognitionResults(results: Bundle?, stage: String): Boolean {
        if (!isListening) return false

        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
        if (matches.isEmpty()) return false

        for (candidate in matches) {
            val normalized = normalizeTranscript(candidate)
            AppLogger.d(TAG, "Wake phrase $stage candidate: '$candidate' -> '$normalized'")
            if (matchesWakePhrase(normalized)) {
                val elapsedMs = System.currentTimeMillis() - lastArmedAtMs
                AppLogger.i(TAG, "Wake phrase detected from $stage result after ${elapsedMs}ms: '$candidate'")
                val callback = onDetected
                stopInternal(clearCallbacks = false)
                callback?.invoke()
                return true
            }
        }

        return false
    }

    private fun matchesWakePhrase(normalized: String): Boolean {
        val phrase = normalizeTranscript(wakePhrase)
        return normalized == phrase ||
            normalized.startsWith("$phrase ") ||
            normalized.endsWith(" $phrase") ||
            normalized.contains(" $phrase ")
    }

    private fun normalizeTranscript(text: String): String {
        return text
            .lowercase(Locale.US)
            .replace(Regex("[^a-z\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun stopInternal(clearCallbacks: Boolean) {
        isListening = false
        mainHandler.removeCallbacks(restartRunnable)
        SpeechRecognizerGate.release(OWNER)
        mainHandler.post {
            try {
                recognizer?.cancel()
            } catch (_: Exception) {
            }
            try {
                recognizer?.destroy()
            } catch (_: Exception) {
            }
            recognizer = null
        }
        if (clearCallbacks) {
            onDetected = null
            onFailure = null
        }
        AppLogger.i(TAG, "Stopped wake phrase listener")
    }

    private fun failAndStop(message: String) {
        val callback = onFailure
        stopInternal(clearCallbacks = false)
        callback?.invoke(message)
    }

    private fun resetRecognizer(): SpeechRecognizer? {
        try {
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = createRecognizer()?.also {
            it.setRecognitionListener(this)
        }
        return recognizer
    }

    private fun createRecognizer(): SpeechRecognizer? {
        val service = resolveRecognitionService()
        return if (service != null) {
            AppLogger.i(TAG, "Using wake recognition service ${service.flattenToShortString()}")
            SpeechRecognizer.createSpeechRecognizer(context, service)
        } else {
            AppLogger.w(TAG, "No explicit wake recognition service resolved, using system default")
            SpeechRecognizer.createSpeechRecognizer(context)
        }
    }

    private fun resolveRecognitionService(): ComponentName? {
        val intent = Intent(RecognitionService.SERVICE_INTERFACE)
        val services = context.packageManager.queryIntentServices(intent, 0)
        if (services.isEmpty()) return null

        val filtered = services.filter {
            val pkg = it.serviceInfo.packageName
            pkg != "com.google.android.tts" && !pkg.contains("bixby", ignoreCase = true)
        }

        val preferred = filtered.firstOrNull {
            it.serviceInfo.packageName.contains("google", ignoreCase = true)
        } ?: filtered.firstOrNull {
            val pkg = it.serviceInfo.packageName.lowercase(Locale.US)
            pkg.contains("speech") || pkg.contains("recognition")
        } ?: filtered.firstOrNull()

        return preferred?.let { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
    }
}

package app.wakelark.debug

import android.content.Intent
import android.media.AudioFormat
import android.os.Bundle
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import app.wakelark.util.AppLogger

/**
 * Stand-ins for the two system speech services an emulator image lacks, so the app's own
 * recognizer and TTS code paths run in tools/emu-smoke.sh. Emulator build only (src/emulator).
 * tools/emu-smoke.sh makes them the system defaults with `settings put secure ...`.
 */
object StubSpeech {
    @Volatile var listener: RecognitionService.Callback? = null

    /** What the next start does: "ok" listens, "error5" fails the way the v47 recognizer did, "empty" listens and then hears nothing (an empty result). */
    @Volatile var mode = "ok"

    /** Delivers [text] as the recognizer's final result to the listen that is open. False when none is. */
    fun hear(text: String): Boolean {
        val cb = listener ?: return false
        listener = null
        try {
            cb.beginningOfSpeech()
            cb.endOfSpeech()
            // mode "empty": the recognizer answers with an empty result, the blank-result case (v54 round 2 card steps).
            cb.results(Bundle().apply {
                putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(if (mode == "empty") "" else text))
                putFloatArray(SpeechRecognizer.CONFIDENCE_SCORES, floatArrayOf(0.9f))
            })
        } catch (e: Exception) {
            AppLogger.w("StubSpeech", "hear failed: ${e.javaClass.simpleName}")
            return false
        }
        return true
    }
}

class StubRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent, callback: Callback) {
        if (StubSpeech.mode == "error5") { callback.error(SpeechRecognizer.ERROR_CLIENT); return }
        StubSpeech.listener = callback
        callback.readyForSpeech(Bundle())
    }
    override fun onStopListening(callback: Callback) {
        // A real recognizer ends with "no speech" when nothing was said; so does this one.
        if (StubSpeech.listener === callback) { StubSpeech.listener = null; callback.error(SpeechRecognizer.ERROR_NO_MATCH) }
    }
    override fun onCancel(callback: Callback) { if (StubSpeech.listener === callback) StubSpeech.listener = null }
}

/** Speaks silence, for about as long as the sentence would take at 60 ms a word, then reports done. */
class StubTtsService : TextToSpeechService() {
    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?) = TextToSpeech.LANG_AVAILABLE
    override fun onGetLanguage(): Array<String> = arrayOf("eng", "USA", "")
    override fun onLoadLanguage(lang: String?, country: String?, variant: String?) = TextToSpeech.LANG_AVAILABLE
    override fun onStop() {}
    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val words = request.charSequenceText?.split(' ')?.size ?: 1
        val ms = (words * 60).coerceIn(80, 2000)
        callback.start(16000, AudioFormat.ENCODING_PCM_16BIT, 1)
        var left = 16000 * 2 * ms / 1000
        while (left > 0) {
            val n = minOf(left, callback.maxBufferSize)
            callback.audioAvailable(ByteArray(n), 0, n)
            left -= n
        }
        callback.done()
    }
}

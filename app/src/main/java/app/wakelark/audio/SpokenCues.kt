package app.wakelark.audio

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.wakelark.util.AppLogger
import java.io.File
import java.util.Locale

/**
 * Spoken status cues ("Listening", "Thinking", "Stopped listening") in place of tones,
 * so the state is obvious without decoding a beep. Each phrase is synthesized once with
 * the phone's own TTS into a wav under filesDir/cues/ and then played like any other cue,
 * so it costs nothing per turn and follows the same audio routing. The Settings switch
 * "Spoken cues" turns them off; callers then fall back to the configured tones.
 */
object SpokenCues {
    private const val TAG = "SpokenCues"

    /** Bump to force re-synthesis (phrase or voice change). */
    private const val VERSION = 2

    val PHRASES = linkedMapOf(
        "listening" to "Listening.",
        "thinking" to "Thinking.",
        "stopped" to "Stopped listening.",
        "missed" to "Didn't catch that.",
        "pan" to "Pan slowly."
        // No "cancelled": cancel is always the tone (CNF-8), so a driver never hears a spoken ending to a request.
    )

    private var tts: TextToSpeech? = null

    private fun dir(context: Context) = File(context.filesDir, "cues/v$VERSION").apply { mkdirs() }

    private fun enabled(context: Context) =
        app.wakelark.settings.SettingsManager.getInstance(context).isSpokenCues()

    fun file(context: Context, key: String): File? {
        if (!enabled(context)) return null
        return File(dir(context), "$key.wav").takeIf { it.exists() && it.length() > 1000 }
    }

    /** Synthesize any missing phrase files in the background. Safe to call repeatedly. */
    fun prepare(context: Context) {
        if (!enabled(context) || tts != null) return
        val missing = PHRASES.keys.filter { file(context, it) == null }
        if (missing.isEmpty()) return
        val appContext = context.applicationContext
        tts = TextToSpeech(appContext) { status ->
            val engine = tts
            if (status != TextToSpeech.SUCCESS || engine == null) {
                AppLogger.e(TAG, "cue TTS init failed status=$status — tones stay in use")
                shutdown()
                return@TextToSpeech
            }
            engine.language = Locale.US
            engine.voices.orEmpty()
                .filter { it.locale.language == "en" && it.locale.country == "US" && !it.isNetworkConnectionRequired &&
                    !it.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
                .maxWithOrNull(compareBy({ it.quality }, { -it.latency }))
                ?.let { engine.voice = it }
            var remaining = missing.size
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) {
                    if (File(dir(appContext), "$id.wav.tmp").renameTo(File(dir(appContext), "$id.wav"))) AppLogger.i(TAG, "cue ready: $id")
                    else AppLogger.e(TAG, "cue rename failed: $id")
                    if (--remaining == 0) shutdown()
                }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    AppLogger.e(TAG, "cue synthesis failed: $id")
                    if (--remaining == 0) shutdown()
                }
            })
            for (key in missing) {
                if (engine.synthesizeToFile(PHRASES.getValue(key), Bundle(), File(dir(appContext), "$key.wav.tmp"), key) != TextToSpeech.SUCCESS) {
                    AppLogger.e(TAG, "cue synthesis rejected: $key")
                    if (--remaining == 0) shutdown()
                }
            }
        }
    }

    private fun shutdown() {
        tts?.shutdown()
        tts = null
    }
}

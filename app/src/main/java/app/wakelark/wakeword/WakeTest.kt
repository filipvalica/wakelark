package app.wakelark.wakeword

import android.content.Context

/**
 * The listener a wake test runs: the same choice and tuning the service makes, so the test
 * says how the real wake phrase will do. Shared by Settings' Test Wake Phrase and the guided
 * setup's wake step, which used to be one copy inside SettingsActivity.
 */
object WakeTest {
    const val DURATION_MS = 20_000L

    fun engine(
        context: Context,
        onDevice: Boolean,
        phrase: String,
        name: String,
        sensitivity: Float,
        micGain: Float,
        filter: Boolean,
        model: String,
        meter: (Float) -> Unit,
    ): WakeWordEngine =
        if (onDevice && KwsWakeWordEngine.supports(context, phrase, name)) {
            KwsWakeWordEngine(context, sensitivity, phrase, name).apply {
                setMicGain(micGain)
                cleanup = filter
                onRmsChanged = meter
            }
        } else {
            SpeechRecognizerWakeEngine(context, phrase, sensitivity).apply {
                setMicGain(micGain)
                onRmsChanged = meter
            }
        }

    /** The level meter's 0 to 100 from the engine's rms in dB. */
    fun meterLevel(rmsdB: Float): Int = (((rmsdB + 2f).coerceIn(0f, 20f) / 20f) * 100f).toInt()
}

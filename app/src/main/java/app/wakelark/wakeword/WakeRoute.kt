package app.wakelark.wakeword

/**
 * The listening setup as one short key: which mic the wake recorder really got and which audio
 * outputs are connected. The same phrase is 22 dB quieter on a Bluetooth mic than on the phone mic
 * (2026-11-03: median peak -40 against -18 dBFS), and a car, earbuds and a bare phone each need their
 * own gain and calibration, so what the app learns is filed under this key. Pure, so it is table-tested.
 */
object WakeRoute {
    private const val TYPE_BUILTIN_MIC = 15

    /**
     * [micType]: AudioDeviceInfo type the recorder is routed to (null unknown). [outputs]: the connected
     * Bluetooth or wired outputs joined with "+", or "none" (WakeClips.outputs).
     */
    fun key(micType: Int?, outputs: String): String {
        val mic = when (micType) {
            TYPE_BUILTIN_MIC -> "phone"
            null -> "unknown"
            else -> "headset"
        }
        val out = outputs.lowercase().replace(Regex("[^a-z0-9+]+"), "-").trim('-', '+').take(40)
        return if (out.isEmpty() || out == "none") mic else "$mic+$out"
    }

    /** The words for a spoken line: "the phone mic alone", "the phone mic with Buds connected". */
    fun spoken(key: String): String {
        val parts = key.split('+', limit = 2)
        val mic = when (parts[0]) { "phone" -> "the phone mic"; "headset" -> "the headset mic"; else -> "the microphone" }
        return if (parts.size < 2) "$mic alone" else "$mic with ${parts[1].replace('-', ' ').replace('+', ' ')} connected"
    }
}

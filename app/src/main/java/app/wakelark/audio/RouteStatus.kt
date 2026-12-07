package app.wakelark.audio

/**
 * The header's device line, built on [RouteLabel]: the device, the mic that is live, and what is limiting
 * listening right now, on one line: "Example Buds, device mic, Noisy". No setting; it only shows what the app
 * already decided. Pure, so the wording is table-tested.
 */
object RouteStatus {
    data class State(
        val label: String,
        /** The mic the wake listener really got, or null while the listener is not running. */
        val mic: Mic? = null,
        val noisy: Boolean = false,
        /** Another app's call is live ("In a call (Meet)"); a blank name reads "other app". */
        val inCall: Boolean = false,
        val callApp: String? = null,
        /** Why talk-over is paused ("noise", "call"), or null. */
        val talkOverPaused: String? = null,
        /** The mic guard moved this connection to the phone mic because the device mic was silent. */
        val deviceSilent: Boolean = false,
    )

    const val SEPARATOR = " · "

    fun line(s: State): String {
        val parts = ArrayList<String>()
        parts += s.label
        s.mic?.let { parts += it.label }
        if (s.deviceSilent) parts += MicGuard.BADGE
        if (s.inCall) parts += "In a call (${s.callApp?.takeIf { it.isNotBlank() } ?: "other app"})"
        if (s.noisy) parts += "Noisy"
        s.talkOverPaused?.let { parts += "Talk-over paused: $it" }
        return parts.joinToString(SEPARATOR)
    }

    /** A spoken or accessibility reading of the same state. */
    fun description(s: State): String = line(s).replace(SEPARATOR, ", ")
}

/**
 * What the wake listener and the service know for the header line: written by the engine and the service, read by the
 * badge once a second or two. Plain fields; nothing here decides anything.
 */
object LiveStatus {
    @Volatile var mic: Mic? = null
    @Volatile var noisy = false
    @Volatile var talkOverPaused: String? = null
    @Volatile var callApp: String? = null

    fun clearListener() { mic = null; noisy = false; talkOverPaused = null }
}

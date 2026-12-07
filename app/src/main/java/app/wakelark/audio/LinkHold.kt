package app.wakelark.audio

/**
 * How long the Bluetooth voice link stays up after a conversation ends.
 *
 * The link used to be dropped the moment the conversation went back to the wake word. The next "Hey Isaac"
 * then met a headset still reconnecting (2026-11-05 13:55 and 14:05: the link dropped 1.5 s after the end, and the
 * next conversation spent 1.3 s bringing it back before it could listen). The link now stays for
 * [LINGER_MS] after a conversation, and a new conversation inside that time takes it over untouched.
 *
 * Owner decision 2026-11-05: idle wake listens on the mic the device's calibration or override picks, without
 * switching. So when that mic is the device's own (the link is only taken then, see ConversationAudio.acquire), the
 * link is kept for as long as the app is armed ([IDLE]), not a minute. It is let go when music starts (the call
 * profile would turn the music into call quality; Android cannot play music in full quality and hold the mic at once),
 * during a call, with voice mode off, or when the device mic turns out silent; it is taken back when the music stops.
 * [LINGER_MS] is kept for the case where the device mic is not wanted while idle (not used by default).
 */
object LinkHold {
    /**
     * A held link whose headset mic has gone is stale and must be released, whatever the hold rules say:
     * 2026-11-06 20:02 the headset left, the hold stayed, and the phone sat in call mode on the earpiece.
     * Also used before a wake: with no headset mic there is no link to wait for.
     */
    fun stale(holding: Boolean, headsetMicPresent: Boolean): Boolean = holding && !headsetMicPresent

    const val LINGER_MS = 60_000L
    /** Hold with no countdown: until music, a call, voice mode off, a silent mic or the device leaving. */
    const val IDLE = Long.MAX_VALUE

    fun lingerMs(voiceMode: Boolean, musicActive: Boolean, inCall: Boolean, holding: Boolean): Long =
        if (holding && voiceMode && !musicActive && !inCall) IDLE else 0L

    /**
     * A device that drops an idle link this soon after it was taken refuses idle holds (2026-11-05 19:00, a car system:
     * the link dropped 1.3 s after each take and the app took it again every 2 to 3 s, so the car flashed reconnect
     * dialogs and the phone stayed in call mode with all sound on the phone). Idle wake then stays on the phone mic
     * until the device connects again; conversations still take the link.
     */
    const val QUICK_DROP_MS = 10_000L

    fun refusedIdle(heldForMs: Long): Boolean = heldForMs in 0 until QUICK_DROP_MS

    /** Take the link for idle wake listening: the device mic is chosen, nothing else needs the audio, and the device has not refused. */
    fun takeForIdle(voiceMode: Boolean, musicActive: Boolean, inCall: Boolean, holding: Boolean, conversation: Boolean, refused: Boolean = false): Boolean =
        voiceMode && !musicActive && !inCall && !holding && !conversation && !refused

    /** Let an idle hold go: music started, a call began or voice mode went off. */
    fun dropIdle(lingering: Boolean, musicActive: Boolean, inCall: Boolean, voiceMode: Boolean): Boolean =
        lingering && (musicActive || inCall || !voiceMode)

    fun logLine(ms: Long) = when {
        ms == IDLE -> "keeping the Bluetooth voice link while armed: the device mic is the one chosen for wake listening"
        ms > 0L -> "keeping the Bluetooth voice link for ${ms / 1000} s for the next \"Hey\""
        else -> "releasing the Bluetooth voice link now"
    }
}

/**
 * The Bluetooth voice link (SCO) as the system last reported it, for the wake recorder: opening a recorder on the
 * headset's mic before the link is up gives a second or more of silence (95 arms on 2026-11-05, median 1.1 s).
 */
object ScoLink {
    @Volatile var connected = false

    /** The link carries audio now: reported connected, or held by a conversation whose communication device is the headset. */
    fun up(heldAndReady: Boolean): Boolean = connected || heldAndReady
}

package app.wakelark.service

/**
 * A turn that is "in flight" but has nothing behind it: no voice playing, no reply stream, no
 * look or other job. A speak() the TTS engine rejected leaves exactly this, and
 * [StuckListen] ignores in-flight turns on purpose. After [AFTER_MS] of it the service ends the
 * conversation with the error tone instead of sitting mute.
 */
object SpeakWatchdog {
    /** Longer than any single phone job (a screenshot, a still, a fix) takes on its own timeout. */
    const val AFTER_MS = 30_000L

    fun idleNow(
        voiceActive: Boolean,
        turnInFlight: Boolean,
        speaking: Boolean,
        listening: Boolean,
        streamActive: Boolean,
        jobActive: Boolean,
        startingUp: Boolean,
    ): Boolean = voiceActive && turnInFlight && !speaking && !listening && !streamActive && !jobActive && !startingUp

    fun track(idleNow: Boolean, idleSince: Long, now: Long): Long = StuckListen.track(idleNow, idleSince, now)

    fun stuck(idleSince: Long, now: Long): Boolean = idleSince != 0L && now - idleSince >= AFTER_MS
}

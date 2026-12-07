package app.wakelark.service

/**
 * Keeps the wake-phrase listener alive. The listener's own loop can die (microphone busy,
 * audioserver restart, a Bluetooth reset) and nothing used to start it again until the next
 * conversation ended. Two triggers feed this: the listener's error callback
 * ([delayAfterError]) and a once-a-second check that sees an idle service whose listener is not
 * running ([shouldRearm]). Both back off: after an error 2, 5, 15 s, then every 30 s; the once-a-second
 * check waits at least [GRACE_MS] (so 5, 5, 15, 30 s).
 */
class WakeRearm(private val graceMs: Long = GRACE_MS) {
    private var attempts = 0
    private var offSince = NONE
    private var onSince = NONE

    /** How long to wait before re-arming after the listener reported an error; counts as an attempt. */
    fun delayAfterError(): Long = backoffMs(attempts++)

    /**
     * Called once a second. [expected]: voice mode on, idle, no manual mic, no call. [listening]:
     * the engine says it is running. True when the listener should be started now.
     */
    fun shouldRearm(nowMs: Long, expected: Boolean, listening: Boolean): Boolean {
        if (!expected) { offSince = NONE; onSince = NONE; return false }
        if (listening) {
            offSince = NONE
            if (onSince == NONE) onSince = nowMs
            if (nowMs - onSince >= HEALTHY_MS) attempts = 0
            return false
        }
        onSince = NONE
        if (offSince == NONE) { offSince = nowMs; return false }
        val wait = maxOf(graceMs, backoffMs(attempts))
        if (nowMs - offSince < wait) return false
        attempts++
        offSince = nowMs
        return true
    }

    fun attempts(): Int = attempts

    companion object {
        private const val NONE = -1L
        const val GRACE_MS = 5_000L
        /** Listening this long without a break counts as healthy: the backoff starts over. */
        const val HEALTHY_MS = 60_000L
        private val STEPS = longArrayOf(2_000L, 5_000L, 15_000L)
        const val LONG_MS = 30_000L

        fun backoffMs(attempt: Int): Long = if (attempt < 0) STEPS[0] else if (attempt < STEPS.size) STEPS[attempt] else LONG_MS
    }
}

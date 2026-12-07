package app.wakelark.service

/**
 * Sleep timer (request 2026-11-17): voice mode turns itself off when no wake has come for the
 * set time, so an app left armed stops holding the mic and the wake listener. It counts from the
 * last wake (each wake, button press or typed turn restarts it), or from arming when there has
 * been none. No off position (15 minutes to 24 hours, default 1 hour). It makes no sound when it
 * fires, so it cannot interrupt anyone in a public place. A conversation, a phone call or camera
 * mode in progress pushes it back by [BUSY_RETRY_MS] instead of cutting it. Pure.
 */
object SleepTimer {
    const val MIN_MINUTES = 15
    const val MAX_MINUTES = 24 * 60
    const val STEP_MINUTES = 15
    const val DEFAULT_MINUTES = 60
    const val BUSY_RETRY_MS = 60_000L

    sealed class Next {
        /** Look again after [ms]. */
        data class Wait(val ms: Long) : Next()
        object TurnOff : Next()
    }

    fun clamp(minutes: Int): Int = minutes.coerceIn(MIN_MINUTES, MAX_MINUTES)

    /**
     * [fromMs] is the last wake or the arming, [nowMs] the same clock (elapsed realtime). A start
     * time in the future (a reboot reset the clock) counts from now.
     */
    fun next(nowMs: Long, fromMs: Long, minutes: Int, busy: Boolean): Next {
        val from = if (fromMs > nowMs) nowMs else fromMs
        val left = from + clamp(minutes) * 60_000L - nowMs
        return when {
            left > 0 -> Next.Wait(left)
            busy -> Next.Wait(BUSY_RETRY_MS)
            else -> Next.TurnOff
        }
    }

    /** The slider's value text: "1 h 30 min", "45 min". */
    fun short(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h == 0 -> "$m min"
            m == 0 -> "$h h"
            else -> "$h h $m min"
        }
    }
}

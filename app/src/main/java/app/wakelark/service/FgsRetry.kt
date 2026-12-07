package app.wakelark.service

/**
 * Whether to try the foreground start again after Android refused it.
 *
 * It used to retry every 1.5 s with no end. On 2026-10-29 17:22:20 the first launch of v41 ran the
 * setup screen with no microphone permission yet; the service had been started by the app's
 * re-arm, the microphone type was refused for want of the permission, and the retry fired every
 * 1.5 s for as long as setup stayed open (and the same loop sat in the v39 log at 14:00). Without
 * the permission no retry can succeed, and the next start intent after it is granted tries
 * again, so the timer waits for that; with it, the refusal is a screen-state refusal that clears
 * within seconds, so the retries stop after [MAX_RETRIES].
 */
object FgsRetry {
    const val DELAY_MS = 1_500L
    const val MAX_RETRIES = 10

    /** Delay before retry number [retriesDone] + 1, or null to stop. */
    fun nextDelayMs(retriesDone: Int, micGranted: Boolean): Long? =
        if (!micGranted || retriesDone >= MAX_RETRIES) null else DELAY_MS
}

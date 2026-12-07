package app.wakelark.camera

/**
 * Watch mode's on-phone gate: decides, from a few tiny luma pictures a second,
 * when the scene is worth one look. Nothing leaves the phone for a still bench. A frame fires
 * when the view has moved away from the last one sent (mean absolute difference over
 * [Config.changeAbove]), then held still for [Config.stillMs] (hands out of the way, no
 * shaking), is sharp enough, and at least the interval has passed since the last frame sent.
 * A change that reverts before it fires, a hand passing through, is forgotten. Pure Kotlin;
 * the clock is passed in. Thresholds are first guesses to tune from the soak-test logs.
 */
class WatchGate(private val cfg: Config = Config()) {
    data class Config(
        /** Mean difference (0-255) from the last frame sent that counts as "the scene changed". */
        val changeAbove: Double = 6.0,
        /** Mean difference from the previous grid under which the view is "still". */
        val stillBelow: Double = 2.0,
        val stillMs: Long = 500L,
        /** The frame must be at least this share of the sharpest recently seen, and above [minSharpness]. */
        val minSharpRatio: Double = 0.5,
        val minSharpness: Double = 5.0,
    )

    private var reference: LumaGrid? = null
    private var previous: LumaGrid? = null
    private var stillSince = -1L
    private var lastSentAt = Long.MIN_VALUE / 2
    private var snoozeUntil = Long.MIN_VALUE / 2
    private var sharpRef = 0.0

    /** How far the view had moved from the last frame sent when the gate last fired; the remark limiter reads it. */
    @Volatile var lastChange = 0.0
        private set

    @Synchronized
    fun reset() {
        reference = null; previous = null; stillSince = -1
        lastSentAt = Long.MIN_VALUE / 2; snoozeUntil = Long.MIN_VALUE / 2; sharpRef = 0.0; lastChange = 0.0
    }

    /** True when this grid is the one to send now. [intervalMs] is the cap between gated frames. */
    @Synchronized
    fun offer(nowMs: Long, grid: LumaGrid, sharpness: Double, intervalMs: Long): Boolean {
        sharpRef = maxOf(sharpness, sharpRef * 0.95)
        val prev = previous
        previous = grid
        val ref = reference
        if (ref == null || ref.w != grid.w || ref.h != grid.h) { reference = grid; return false }
        val change = LumaGrid.meanAbsDiff(grid, ref)
        if (change < cfg.changeAbove) { stillSince = -1; return false }
        val still = prev != null && LumaGrid.meanAbsDiff(grid, prev) < cfg.stillBelow
        if (still) { if (stillSince < 0) stillSince = nowMs } else stillSince = -1
        if (stillSince < 0 || nowMs - stillSince < cfg.stillMs) return false
        if (sharpness < cfg.minSharpness || sharpness < cfg.minSharpRatio * sharpRef) return false
        if (nowMs - lastSentAt < intervalMs || nowMs < snoozeUntil) return false
        lastChange = change
        return true
    }

    /** The grid just offered was sent (a gated frame, or a spoken-question frame): it is the new reference. */
    @Synchronized
    fun sent(nowMs: Long) {
        reference = previous
        lastSentAt = nowMs
        stillSince = -1
    }

    /** The service could not take the frame (busy, user talking): try again after [forMs], keeping the pending change. */
    @Synchronized
    fun snooze(nowMs: Long, forMs: Long) { snoozeUntil = nowMs + forMs }
}

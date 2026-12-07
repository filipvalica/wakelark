package app.wakelark.wakeword

/**
 * Speech over Isaac's reply, judged against the noise the mic has been hearing, not against
 * the quietest moment of the last 3 s.
 *
 * Why (2026-10-30 16:08-16:12, walking next to traffic with earbuds): twelve talk-over stops
 * from passing cars, peaks -27 to -39 dBFS over floors of -59 to -74 dBFS. The old gate took
 * the minimum of 3 s as the floor, so any car after a gap read as speech. Now the floor is a
 * low percentile of the last 10 s, taken during the reply itself, and chunks that are part of
 * a candidate run do not raise it. Levels are voice-band (see [VoiceBand]). Pure, so the
 * thresholds are table-tested.
 *
 * Inferred values (not yet drive-tested): [ABOVE_FLOOR_DB], [FLOOR_PERCENTILE].
 */
internal class TalkOverGate(private val minDb: Float = MIN_DB, private val aboveFloorDb: Float = ABOVE_FLOOR_DB) {
    companion object {
        const val TRIGGER_CHUNKS = 3        // 300 ms at 100 ms a chunk
        const val ABOVE_FLOOR_DB = 18f
        const val MIN_DB = -42f
        const val SETTLE_MS = 600L
        const val FLOOR_WINDOW = 100        // 10 s
        const val FLOOR_PERCENTILE = 0.25f
        private const val WARMUP = 5
    }
    private var start = 0L
    private var run = 0
    private val running = RunningFloor(WARMUP)

    /** The running floor in dB: low percentile of the recent window. */
    fun floor(): Float = running.floor()

    /** Loud enough to count as his voice by the same rule as the trigger, against the floor learned so far. */
    fun isVoice(db: Float): Boolean = above(db, floor())

    private fun above(db: Float, floor: Float) = db >= minDb && db - floor >= aboveFloorDb

    fun add(db: Float, now: Long): Boolean {
        if (start == 0L) start = now
        val above = running.judge(db, ::above)
        if (now - start < SETTLE_MS) return false
        run = if (above) run + 1 else 0
        return run >= TRIGGER_CHUNKS
    }
}

/**
 * The running noise floor shared by [TalkOverGate] and [SpeechBursts]: a low percentile of the last
 * 10 s of chunk levels. During the first [warmup] chunks the window minimum stands in for it.
 */
internal class RunningFloor(private val warmup: Int) {
    private val recent = ArrayDeque<Float>()

    /** The floor in dB: low percentile of the recent window, 0 before there is any audio. */
    fun floor(): Float {
        if (recent.isEmpty()) return 0f
        val sorted = recent.sorted()
        return sorted[((sorted.size - 1) * TalkOverGate.FLOOR_PERCENTILE).toInt()]
    }

    /** Whether [db] is above the floor by [isAbove]; the level joins the window only when it is not, so a candidate run does not teach the floor that speech is normal. */
    fun judge(db: Float, isAbove: (Float, Float) -> Boolean): Boolean {
        val above = isAbove(db, if (recent.size < warmup) (recent.minOrNull() ?: db) else floor())
        if (!above) {
            recent.addLast(db)
            if (recent.size > TalkOverGate.FLOOR_WINDOW) recent.removeFirst()
        }
        return above
    }
}

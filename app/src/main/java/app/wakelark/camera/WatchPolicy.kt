package app.wakelark.camera

/**
 * The numbers behind watch mode that are not the gate itself: the cap between
 * gated frames, how the phone's heat slows the analysis stream down, when camera mode closes for
 * lack of speech, and how often an unprompted remark may be spoken. Pure Kotlin.
 */
object WatchPolicy {
    const val DEFAULT_INTERVAL_S = 10
    const val MIN_INTERVAL_S = 10
    const val MAX_INTERVAL_S = 60
    /** Watch cap while the phone is hot. */
    const val HOT_INTERVAL_S = 30
    const val BASE_ANALYSIS_MS = 300L
    const val IDLE_CLOSE_MS = 5 * 60_000L
    /** Headroom above which the phone is "hot", and above which watching pauses (PowerManager.getThermalHeadroom). */
    const val HOT_AT = 0.85f
    const val PAUSE_AT = 0.95f
    /** A level is left only this far below the line that entered it, so a reading on the line does not flip every 10 s. */
    const val HYSTERESIS = 0.05f

    enum class Thermal { NORMAL, HOT, PAUSED }

    fun clampIntervalS(s: Int) = s.coerceIn(MIN_INTERVAL_S, MAX_INTERVAL_S)

    /**
     * [headroom] is PowerManager.getThermalHeadroom (NaN when the phone has none); [status] is
     * currentThermalStatus (0 none ... 3 severe), the fallback for that case.
     */
    fun thermal(headroom: Float, status: Int, previous: Thermal): Thermal {
        if (headroom.isNaN()) return when {
            status >= 3 -> Thermal.PAUSED
            status == 2 -> Thermal.HOT
            else -> Thermal.NORMAL
        }
        val pauseAt = if (previous == Thermal.PAUSED) PAUSE_AT - HYSTERESIS else PAUSE_AT
        val hotAt = if (previous != Thermal.NORMAL) HOT_AT - HYSTERESIS else HOT_AT
        return when {
            headroom > pauseAt -> Thermal.PAUSED
            headroom > hotAt -> Thermal.HOT
            else -> Thermal.NORMAL
        }
    }

    /** How often the analysis stream is read: 3 a second, 1 a second when hot, one in 3 s when paused (speech looks still need a recent frame). */
    fun analysisIntervalMs(level: Thermal) = when (level) {
        Thermal.NORMAL -> BASE_ANALYSIS_MS
        Thermal.HOT -> 1_000L
        Thermal.PAUSED -> 3_000L
    }

    /** How long a look waits for a frame newer than a zoom or focus change: one analysis interval plus a margin, at least 400 ms. */
    fun settleWaitMs(level: Thermal): Long = maxOf(400L, analysisIntervalMs(level) + 150L)

    /** The cap between gated frames; null while paused (no gated frames at all). */
    fun gateIntervalMs(settingS: Int, level: Thermal): Long? = when (level) {
        Thermal.NORMAL -> clampIntervalS(settingS) * 1000L
        Thermal.HOT -> maxOf(clampIntervalS(settingS), HOT_INTERVAL_S) * 1000L
        Thermal.PAUSED -> null
    }

    /** Camera mode closes after 5 minutes without speech, unless it is watching. */
    fun shouldCloseIdle(idleMs: Long, watching: Boolean) = !watching && idleMs > IDLE_CLOSE_MS
}

/**
 * Keeps watch mode from nagging (phase 2 pass: no more than one unprompted remark per 2
 * minutes unless something actually changed). A remark inside the gap is allowed only when the
 * scene moved a lot ([bigChange], mean difference 0-255); otherwise it is dropped and counted.
 */
class RemarkLimiter(private val minGapMs: Long = 120_000L, private val bigChange: Double = 30.0) {
    private var lastSpokeAt = Long.MIN_VALUE / 2

    fun allow(nowMs: Long, change: Double): Boolean = nowMs - lastSpokeAt >= minGapMs || change >= bigChange

    fun spoke(nowMs: Long) { lastSpokeAt = nowMs }
    fun reset() { lastSpokeAt = Long.MIN_VALUE / 2 }
}

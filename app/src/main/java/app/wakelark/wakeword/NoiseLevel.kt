package app.wakelark.wakeword

/**
 * How noisy the surroundings are, one helper for two decisions: talk-over pauses (only the
 * wake phrase and stop words interrupt, BRG-6) and the road-noise filter turns on by itself.
 * High when the typical level of the last 10 s is loud, or when separate bursts keep
 * coming (passing cars). Back to normal only after [CALM_MS] (8 s) of calm, counted in elapsed
 * time, so one quiet gap between cars does not flip it. The mic is not always listening (a
 * conversation turn takes it for seconds), so a silence longer than [STALE_MS] forgets the
 * levels but keeps the state and the calm clock: otherwise a quiet conversation never clears it.
 * Inferred thresholds, to be checked on a walk and a drive.
 */
internal class NoiseLevel(private val highMedianDb: Float = HIGH_MEDIAN_DB) {
    companion object {
        const val WINDOW = 100
        const val HIGH_MEDIAN_DB = -50f
        const val BURST_ABOVE_DB = 15f
        const val BURST_GAP_CHUNKS = 3
        const val HIGH_BURSTS = 4
        const val CALM_MS = 8_000L
        const val STALE_MS = 3_000L

        fun logLine(high: Boolean, talkOverPaused: Boolean) =
            if (high) (if (talkOverPaused) "Noise: high, talk-over paused" else "Noise: high")
            else (if (talkOverPaused) "Noise: normal, talk-over on" else "Noise: normal")
    }
    private val recent = ArrayDeque<Float>()
    private var lastAt = 0L
    private var calmSince = 0L
    var high = false
        private set

    /** Feed one chunk level; returns the new state when it changed, else null. */
    fun add(db: Float, now: Long): Boolean? {
        if (lastAt != 0L && now - lastAt > STALE_MS) recent.clear()
        lastAt = now
        recent.addLast(db)
        if (recent.size > WINDOW) recent.removeFirst()
        if (recent.size < 20) return null
        val loud = isLoud()
        val before = high
        if (loud) { high = true; calmSince = 0L } else if (high) {
            if (calmSince == 0L) calmSince = now
            if (now - calmSince >= CALM_MS) { high = false; calmSince = 0L }
        }
        return if (high != before) high else null
    }

    private fun isLoud(): Boolean {
        val sorted = recent.sorted()
        val median = sorted[sorted.size / 2]
        if (median >= highMedianDb) return true
        val floor = sorted[(sorted.size - 1) / 10]
        var bursts = 0
        var inBurst = false
        var gap = BURST_GAP_CHUNKS
        for (v in recent) {
            if (v - floor >= BURST_ABOVE_DB) {
                if (!inBurst && gap >= BURST_GAP_CHUNKS) bursts++
                inBurst = true; gap = 0
            } else { inBurst = false; gap++ }
        }
        return bursts >= HIGH_BURSTS
    }
}

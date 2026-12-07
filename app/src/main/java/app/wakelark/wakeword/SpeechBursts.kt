package app.wakelark.wakeword

/**
 * Finds separate bursts of speech in the wake listener's level stream, one value per 100 ms
 * chunk. It judges the voice-band level (300-3400 Hz, see [VoiceBand]) against a running floor, the way
 * [TalkOverGate] does, so engine and road rumble do not count. Two users: the missed-wake capture
 * ([MissCapture]) and the guided calibration ([WakeCalibration]).
 *
 * A "hey isaac" is about a second long with a short gap inside it, so a gap of up to [gapChunks]
 * stays inside one burst; bursts longer than [maxChunks] (a conversation, a song) and shorter than
 * [minChunks] (a click) are dropped. Positions are in chunks since the listener started, so the caller can
 * cut the matching audio out of its ring.
 */
internal class SpeechBursts(
    private val aboveDb: Float = ABOVE_DB,
    private val minChunks: Int = MIN_CHUNKS,
    private val maxChunks: Int = MAX_CHUNKS,
    private val gapChunks: Int = GAP_CHUNKS,
    private val minDb: Float = MIN_DB,
) {
    companion object {
        /** 2026-11-03 car: speech stood 6-12 dB above a -17 dBFS floor, so the margin is small. */
        const val ABOVE_DB = 8f
        const val MIN_CHUNKS = 3
        const val MAX_CHUNKS = 40
        const val GAP_CHUNKS = 4
        const val MIN_DB = -60f
        private const val WARMUP = 10
    }

    /** [startChunk] and [endChunk] are the first and last chunk of the burst (the indexes passed to [add]); [peakDb] the loudest raw chunk level in it. */
    data class Burst(val startChunk: Long, val endChunk: Long, val peakDb: Float) {
        val chunks get() = (endChunk - startChunk + 1).toInt()
    }

    private val running = RunningFloor(WARMUP)
    private var open = false
    private var startChunk = 0L
    private var lastAbove = 0L
    private var aboveRun = 0
    private var peak = -120f

    /** The burst in progress has lasted at least [minChunks] and has not ended. */
    val inBurst get() = open && aboveRun >= minChunks

    /** The running floor in dB (0 before there is any audio). */
    fun floor(): Float = running.floor()

    /**
     * One chunk: [index] its number since the listener started (it keeps counting through skipped chunks, so
     * positions match the audio ring), [bandDb] the voice-band level, [rawDb] the chunk's level for the peak.
     * Returns a burst that has just ended, else null.
     */
    fun add(index: Long, bandDb: Float, rawDb: Float): Burst? {
        val above = running.judge(bandDb) { db, floor -> db >= minDb && db - floor >= aboveDb }
        if (above) {
            if (!open) { open = true; startChunk = index; aboveRun = 0; peak = -120f }
            aboveRun++
            lastAbove = index
            peak = maxOf(peak, rawDb)
            return null
        }
        if (!open) return null
        if (index - lastAbove <= gapChunks) return null
        return close()
    }

    /** Ends a burst still open (the listener stops): returns it if it is long enough. */
    fun flush(): Burst? = if (!open) null else close()

    /** Closes the open burst; it counts only if it was loud long enough and not longer than [maxChunks]. */
    private fun close(): Burst? {
        open = false
        val b = Burst(startChunk, lastAbove, peak)
        return b.takeIf { aboveRun >= minChunks && it.chunks <= maxChunks }
    }
}

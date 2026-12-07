package app.wakelark.diag

import app.wakelark.wakeword.SpeechBursts

/**
 * Likely misses, found after the fact. 2026-11-03 drive: 7 audible "Hey Isaac" attempts the
 * listener never answered sat in the 12 s before 41 detections, unlabeled; the "Missed wake" button
 * was not pressed while driving. When the wake phrase is finally heard, any other speech burst of
 * about a second in the 15 s before it is probably the same phrase said before and missed. Those
 * bursts are cut out and uploaded as kind "miss" (diag/WakeClips), so they feed the wake bench and
 * training with labels and the "Missed wake" button is not needed.
 *
 * Nothing leaves the phone unless "Save wake audio" is on (the same switch as the detection clips),
 * and only short bursts followed within [WINDOW_MS] by a detection qualify, so a conversation in the
 * car is not filed. Pure bookkeeping on chunk positions; the engine cuts the audio.
 */
internal class MissCapture(
    private val windowMs: Long = WINDOW_MS,
    private val maxPerDetection: Int = MAX_PER_DETECTION,
) {
    companion object {
        const val WINDOW_MS = 15_000L
        const val MAX_PER_DETECTION = 3
        const val CHUNK_MS = 100L
        /** The detection's own phrase ended no more than this long before the detection fired. */
        const val OWN_BURST_MS = 3_000L
        /** An earlier burst closer than this to the detection's own burst is the same phrase split by a pause. */
        const val SAME_PHRASE_GAP_MS = 700L
        /** Too short to be a spoken phrase, too long to be one. */
        const val MIN_BURST_MS = 400L
        const val MAX_BURST_MS = 3_500L
        /** A pad kept before and after a burst when the audio is cut out. */
        const val PAD_BEFORE_MS = 1_000L
        const val PAD_AFTER_MS = 800L
        /** 16 kHz mono. */
        const val SAMPLES_PER_MS = 16
    }

    private val bursts = ArrayDeque<SpeechBursts.Burst>()

    /** A burst that has just ended. */
    fun onBurst(b: SpeechBursts.Burst, nowChunk: Long) {
        bursts.addLast(b)
        prune(nowChunk)
    }

    private fun prune(nowChunk: Long) {
        while (bursts.isNotEmpty() && (nowChunk - bursts.first().endChunk) * CHUNK_MS > windowMs) bursts.removeFirst()
    }

    /**
     * The wake phrase was detected at chunk [nowChunk]. [ownBurstOpen]: speech is still going (the phrase's own
     * burst has not ended). Returns the earlier bursts that look like missed tries, oldest first, and forgets all bursts.
     */
    fun onDetection(nowChunk: Long, ownBurstOpen: Boolean): List<SpeechBursts.Burst> {
        prune(nowChunk)
        val list = bursts.toMutableList()
        bursts.clear()
        // The newest burst that ended just before the detection is the phrase that worked.
        val own = if (ownBurstOpen) null else list.lastOrNull()?.takeIf { (nowChunk - it.endChunk) * CHUNK_MS <= OWN_BURST_MS }
        if (own != null) list.remove(own)
        val ownStart = own?.startChunk ?: (nowChunk - 10)
        return list.filter { b ->
            val ms = b.chunks * CHUNK_MS
            ms in MIN_BURST_MS..MAX_BURST_MS && (ownStart - b.endChunk) * CHUNK_MS >= SAME_PHRASE_GAP_MS
        }.takeLast(maxPerDetection)
    }

    /**
     * Where [b] sits in a ring snapshot of [snapshotSize] samples that ends with chunk [nowChunk] (chunks of
     * [chunkSamples]), with the pads, as an inclusive index range; null when too little of the burst is still in the ring.
     */
    fun slice(b: SpeechBursts.Burst, nowChunk: Long, snapshotSize: Int, chunkSamples: Int): IntRange? {
        val endExcl = snapshotSize - (nowChunk - b.endChunk) * chunkSamples
        val start = snapshotSize - (nowChunk - b.startChunk + 1) * chunkSamples
        // start < 0: the burst began before the ring, so endExcl is its surviving length.
        if (start < 0 && endExcl < MIN_BURST_MS * SAMPLES_PER_MS) return null
        val from = (start - PAD_BEFORE_MS * SAMPLES_PER_MS).coerceAtLeast(0L)
        val to = (endExcl + PAD_AFTER_MS * SAMPLES_PER_MS).coerceAtMost(snapshotSize.toLong())
        if (endExcl <= 0 || to - from < MIN_BURST_MS * SAMPLES_PER_MS) return null
        return from.toInt()..(to - 1).toInt()
    }

    /** The x-clip-meta text for one capture. */
    fun meta(b: SpeechBursts.Burst, secondsBeforeDetection: Float, settings: String): String =
        "likely miss, burst ${"%.1f".format(java.util.Locale.US, b.chunks * CHUNK_MS / 1000f)} s peak ${"%.0f".format(java.util.Locale.US, b.peakDb)} dBFS, " +
            "wake heard ${"%.1f".format(java.util.Locale.US, secondsBeforeDetection)} s later, $settings"
}

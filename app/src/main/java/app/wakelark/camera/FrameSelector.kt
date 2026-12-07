package app.wakelark.camera

/**
 * The sharpest recent frame: a phone held in one hand shakes as the user talks, and
 * the frame from the moment the recognizer finished can be the blurred one. The analysis stream
 * offers a few frames a second with a sharpness score; [best] picks the sharpest from the
 * [windowMs] before the end of speech, falling back to the newest. Holds at most [capacity]
 * frames, so memory stays bounded at a few downscaled bitmaps. Pure Kotlin; [T] is the bitmap.
 */
class FrameSelector<T>(private val capacity: Int = 6, private val windowMs: Long = 1_000L) {
    private class Entry<T>(val atMs: Long, val score: Double, val frame: T)

    private val entries = ArrayDeque<Entry<T>>()

    @Synchronized
    fun offer(atMs: Long, score: Double, frame: T) {
        entries.addLast(Entry(atMs, score, frame))
        while (entries.size > capacity) entries.removeFirst()
    }

    @Synchronized
    fun best(endMs: Long): T? {
        val inWindow = entries.filter { it.atMs in (endMs - windowMs)..endMs }
        return (inWindow.maxByOrNull { it.score } ?: entries.lastOrNull())?.frame
    }

    /**
     * The sharpest frame taken at or after [sinceMs] (a zoom or focus change), or null when none
     * is that new yet. Frames before the change show the old zoom and focus and are never sent.
     */
    @Synchronized
    fun bestSince(sinceMs: Long): T? = entries.filter { it.atMs >= sinceMs }.maxByOrNull { it.score }?.frame

    /**
     * The frame to send: the sharpest one since the change, else the best older one. The buffer is
     * not emptied on a change, so a slow analysis stream still has something to send.
     */
    fun pick(sinceMs: Long, endMs: Long): T? = bestSince(sinceMs) ?: best(endMs)

    @Synchronized
    fun clear() = entries.clear()

    companion object {
        /**
         * Variance of the 4-neighbour Laplacian over a luma grid: high on crisp edges, low on
         * motion blur. [luma] is row-major [w] x [h], values 0-255.
         */
        fun laplacianVariance(luma: IntArray, w: Int, h: Int): Double {
            if (w < 3 || h < 3 || luma.size < w * h) return 0.0
            var sum = 0.0
            var sumSq = 0.0
            var n = 0
            for (y in 1 until h - 1) {
                val row = y * w
                for (x in 1 until w - 1) {
                    val i = row + x
                    val lap = (luma[i - 1] + luma[i + 1] + luma[i - w] + luma[i + w] - 4 * luma[i]).toDouble()
                    sum += lap
                    sumSq += lap * lap
                    n++
                }
            }
            val mean = sum / n
            return sumSq / n - mean * mean
        }
    }
}

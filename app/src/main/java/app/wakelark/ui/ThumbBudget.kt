package app.wakelark.ui

/**
 * Size rules for the chat thumbnail cache. Counted in kilobytes, not bitmaps, so a few large
 * decodes cannot take a big share of the heap.
 */
object ThumbBudget {
    private const val MIN_KB = 2 * 1024
    private const val MAX_KB = 8 * 1024

    /** One thirty-second of the heap, kept between 2 and 8 MB. */
    fun cacheKb(maxHeapBytes: Long): Int = (maxHeapBytes / 1024 / 32).coerceIn(MIN_KB.toLong(), MAX_KB.toLong()).toInt()

    /** The cost of one bitmap in the cache's unit; never zero so every entry counts. */
    fun sizeKb(byteCount: Int): Int = (byteCount / 1024).coerceAtLeast(1)
}

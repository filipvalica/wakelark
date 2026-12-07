package app.wakelark.camera

/**
 * The camera frame kept for a question that has to be asked again. In camera mode a
 * spoken question that came back with no words used to be re-asked against whatever the camera saw
 * next, so the user had moved on from the thing they asked about. The frame from the end of the first
 * try is held, and the retried question uses it if it arrives soon enough. Pure; [T] is the bitmap.
 */
class RetryFrame<T> {
    private var frame: T? = null
    private var heldAt = 0L

    fun hold(f: T?, nowMs: Long) { if (f != null) { frame = f; heldAt = nowMs } }

    /** The held frame if it is no older than [maxAgeMs], and then it is gone (one retry per hold). */
    fun take(nowMs: Long, maxAgeMs: Long = MAX_AGE_MS): T? {
        val f = frame
        frame = null
        return if (f != null && nowMs - heldAt in 0..maxAgeMs) f else null
    }

    fun clear() { frame = null }

    val holding: Boolean get() = frame != null

    companion object {
        /** The follow-up window is 8 s and the retry follows the "didn't catch that" cue. */
        const val MAX_AGE_MS = 20_000L
    }
}

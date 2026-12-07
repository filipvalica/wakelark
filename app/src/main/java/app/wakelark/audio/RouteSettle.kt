package app.wakelark.audio

/**
 * A route change or reconnect just happened (earbuds in or out, the call link coming back, the communication device
 * moved). For [SETTLE_MS] after it the end of speech is judged more slowly: the audio path is still settling and a
 * pause in it is not a finished sentence (2026-11-05 14:01 and 14:02: cut off right after a headset reconnect).
 * [EXTRA_GRACE_MS] is added to the wait after Google's end of speech, and a result that looks finished still waits
 * [RESUME_JOIN_MS] for the speaker to carry on; anything heard in that time joins the same utterance.
 */
object RouteSettle {
    const val SETTLE_MS = 30_000L
    const val EXTRA_GRACE_MS = 1_200L
    const val RESUME_JOIN_MS = 1_000L

    @Volatile private var markedAt = Long.MIN_VALUE / 2

    fun mark(nowMs: Long) { markedAt = nowMs }
    fun active(nowMs: Long): Boolean = nowMs - markedAt in 0..SETTLE_MS
    fun graceBonusMs(nowMs: Long): Long = if (active(nowMs)) EXTRA_GRACE_MS else 0L

    /** The continuation wait for a turn: [baseWaitMs] as before, or a short join window for a finished-looking result. */
    fun joinWaitMs(baseWaitMs: Long, blank: Boolean, nowMs: Long): Long =
        if (baseWaitMs > 0L || blank || !active(nowMs)) baseWaitMs else RESUME_JOIN_MS

    fun resetForTest() { markedAt = Long.MIN_VALUE / 2 }

}

package app.wakelark.diag

import app.wakelark.wakeword.ReplyMicTrace
import org.junit.Assert.assertEquals
import org.junit.Test

class KwsWakeClipBufferTest {
    private fun chunk(v: Short) = ShortArray(1_600) { v }

    @Test fun aReplyClipHoldsExactlyItsTraceWindowThenStartsAgain() {
        // reply-clips-on (2026-12-09): one clip per trace line, so the clip and the line cover the same seconds.
        val ring = KwsWakeClipBuffer(ReplyMicTrace.WINDOW_S)
        val trace = ReplyMicTrace(8f)
        val clips = ArrayList<ShortArray>()
        repeat(25 * ReplyMicTrace.CHUNKS_PER_S) { i ->
            val second = i / ReplyMicTrace.CHUNKS_PER_S + 1
            ring.add(chunk(second.toShort()), 1_600)
            if (trace.add(-50f, 8f, "phone") != null) { clips.add(ring.snapshot()); ring.clear() }
        }
        clips.add(ring.snapshot())
        assertEquals(2, clips.size)
        assertEquals(16_000 * 20, clips[0].size)
        assertEquals(1.toShort(), clips[0].first())          // second 1, the wake said 4 s into a reply is in it
        assertEquals(20.toShort(), clips[0].last())
        assertEquals(16_000 * 5, clips[1].size)
        assertEquals(21.toShort(), clips[1].first())
    }

    @Test fun theDefaultRingStillKeepsTwelveSeconds() {
        val ring = KwsWakeClipBuffer()
        repeat(150) { ring.add(chunk(1), 1_600) }
        assertEquals(16_000 * KwsWakeClipBuffer.SECONDS, ring.snapshot().size)
    }
}

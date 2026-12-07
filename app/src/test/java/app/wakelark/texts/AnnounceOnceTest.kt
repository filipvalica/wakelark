package app.wakelark.texts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnnounceOnceTest {
    private val outcomes = mutableListOf<TextReplyFlow.Outcome>()
    private val flow = TextReplyFlow(onOutcome = { _, o -> outcomes += o }) { _, _ -> true }
    private val a = TextReplyFlow.IncomingText("k1", "Messages", "Alex Morgan", "See you at six", sentAt = 5_000L)
    private val b = TextReplyFlow.IncomingText("k2", "Messages", "Sam Lee", "ok")

    @Test
    fun aMessageAlreadyAnnouncedIsNeverQueuedAgain() {
        flow.add(a)
        assertEquals("Message from Alex Morgan. Read it?", flow.announceNext())
        flow.reset()
        flow.add(a)                      // the app re-posts the notification
        assertFalse(flow.hasUnread)
        assertNull(flow.announceNext())
    }

    @Test
    fun aMessageWithNoSendTimeMayRepeatLikeASecondOk() {
        flow.add(b); flow.announceNext(); flow.reset()
        flow.add(b)
        assertTrue(flow.hasUnread)
    }

    @Test
    fun clearHistoryForgetsWhatWasAnnounced() {
        flow.add(a); flow.announceNext(); flow.clear()
        flow.add(a)
        assertTrue(flow.hasUnread)
    }

    @Test
    fun stopWordsStopTheOfferAtOnceAndSetTheRestAside() {
        flow.add(b); flow.add(a)
        flow.announceNext()
        assertEquals(TextReplyFlow.State.OFFERED, flow.state)
        assertTrue(flow.interrupt("stop"))
        assertEquals(TextReplyFlow.State.IDLE, flow.state)
        assertFalse(flow.hasUnread)       // the older one is set aside, not announced next
        assertTrue(outcomes.contains(TextReplyFlow.Outcome.SKIPPED))
    }

    @Test
    fun noDuringTheReadOutStopsItToo() {
        flow.add(a); flow.announceNext()
        flow.handle("yes")                // read it
        assertEquals(TextReplyFlow.State.READ, flow.state)
        assertTrue(flow.interrupt("not now"))
        assertEquals(TextReplyFlow.State.IDLE, flow.state)
    }

    @Test
    fun otherWordsAndIdleFlowsAreNotInterrupts() {
        assertFalse(flow.interrupt("stop"))           // nothing open
        flow.add(a); flow.announceNext()
        assertFalse(flow.interrupt("read it"))
        assertFalse(flow.interrupt("no it's an automated message"))
        assertEquals(TextReplyFlow.State.OFFERED, flow.state)
    }
}

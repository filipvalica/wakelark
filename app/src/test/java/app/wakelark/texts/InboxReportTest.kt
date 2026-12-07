package app.wakelark.texts

import app.wakelark.texts.TextReplyFlow.Outcome
import app.wakelark.texts.TextReplyFlow.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Incoming messages shared with the assistant (2026-10-28 20:28, approved 23:25): off by default. */
class InboxReportTest {
    private val sam = TextReplyFlow.IncomingText("pkg|k1", "Messages", "Sam", "At the store, need anything?", sentAt = 1_700_000_000_000L)

    @Test
    fun sharingOffSendsNothing() {
        assertNull(InboxReport.arrival(false, sam))
        assertNull(InboxReport.status(false, sam, Outcome.ANNOUNCED))
    }

    @Test
    fun arrivalCarriesSenderAppTextAndTime() {
        val a = InboxReport.arrival(true, sam)!!
        assertEquals("message", a["kind"])
        assertEquals("Sam", a["sender"])
        assertEquals("Messages", a["app"])
        assertEquals("At the store, need anything?", a["text"])
        assertEquals(1_700_000_000_000L, a["sent_at"])
        assertEquals(InboxReport.MAX_TEXT, InboxReport.arrival(true, sam.copy(body = "x".repeat(5000)))!!["text"].toString().length)
    }

    @Test
    fun statusJoinsItsArrivalAndCarriesNoContent() {
        val s = InboxReport.status(true, sam, Outcome.READ)!!
        assertEquals(InboxReport.arrival(true, sam)!!["id"], s["id"])
        assertEquals("read", s["status"])
        assertEquals(setOf("kind", "id", "status"), s.keys)
        assertFalse(s["id"].toString().contains("Sam") || s["id"].toString().contains("store"))
        // The same words sent again later are a different message.
        assertNotEquals(InboxReport.id(sam), InboxReport.id(sam.copy(sentAt = sam.sentAt + 60_000)))
    }

    @Test
    fun clearAsksTheServerWhenSharingIsOrWasOn() {
        assertTrue(InboxReport.clearOnServer(sharing = true, everShared = true))
        assertTrue(InboxReport.clearOnServer(sharing = false, everShared = true))
        assertFalse(InboxReport.clearOnServer(sharing = false, everShared = false))
    }

    /** What the flow reports for each message: the record that would have shown the 20:25 miss. */
    @Test
    fun flowReportsWhatItDidWithEachMessage() {
        val log = mutableListOf<Pair<String, Outcome>>()
        val flow = TextReplyFlow(onOutcome = { t, o -> log.add(t.sender to o) }) { _, _ -> true }
        val alex = TextReplyFlow.IncomingText("k2", "Chat", "Alex", "Running late")
        flow.add(alex)
        flow.add(sam)
        flow.announceNext()                        // newest first: Sam
        flow.spoken(true)                          // heard to the end
        flow.handle("yes")                         // read
        flow.spoken(true)
        flow.handle("thanks")                      // a short reply at "Reply?"
        flow.commit()
        flow.announceNext()                        // Alex
        flow.spoken(true)
        assertEquals(Step.Cancelled, flow.handle("no"))
        assertEquals(listOf("Sam" to Outcome.ANNOUNCED, "Sam" to Outcome.READ, "Sam" to Outcome.REPLIED,
            "Alex" to Outcome.ANNOUNCED, "Alex" to Outcome.SKIPPED), log)

        log.clear()
        flow.add(alex)
        flow.add(alex.copy(body = "Running later"))  // same conversation: the older one is replaced
        flow.announceNext()
        flow.spoken(true)
        flow.silence()
        assertEquals(listOf("Alex" to Outcome.REPLACED, "Alex" to Outcome.ANNOUNCED, "Alex" to Outcome.SKIPPED), log)
    }

    /**
     * Announced and read are reported once the line was heard to the end, never when it was
     * handed out: a barge-in or a TTS failure must not tell the server "read aloud" (the 20:25 case).
     */
    @Test
    fun announcedAndReadWaitUntilTheLineWasHeard() {
        val log = mutableListOf<Pair<String, Outcome>>()
        val flow = TextReplyFlow(onOutcome = { t, o -> log.add(t.sender to o) }) { _, _ -> true }
        flow.add(sam)
        flow.announceNext()
        assertEquals(emptyList<Pair<String, Outcome>>(), log)   // handed out, not yet spoken
        flow.spoken(false)                                       // cut off: not reported
        flow.spoken(true)                                        // a later line does not report it either
        flow.handle("yes")
        assertEquals(emptyList<Pair<String, Outcome>>(), log)
        flow.spoken(true)
        assertEquals(listOf("Sam" to Outcome.READ), log)
    }

    @Test
    fun clearDropsQueuedAndRecentMessages() {
        val flow = TextReplyFlow { _, _ -> true }
        flow.add(sam)
        flow.announceNext()
        flow.add(sam.copy(key = "k3"))
        flow.clear()
        assertFalse(flow.hasUnread)
        assertEquals(TextReplyFlow.State.IDLE, flow.state)
        assertEquals(Step.NotMine, flow.handle("replay the last message"))
    }
}

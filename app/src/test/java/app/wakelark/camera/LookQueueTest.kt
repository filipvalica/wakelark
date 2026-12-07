package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LookQueueTest {
    @Test
    fun oneInFlightAndTheNewestWaitingReplacesTheOlder() {
        val q = LookQueue<String>()
        assertEquals("a", q.submit("a", "speech", 0))
        assertNull(q.submit("b", "speech", 2_000))
        assertNull(q.submit("c", "tap", 2_100))
        assertTrue(q.busy)
        assertEquals("c", q.done())       // b was replaced, never sent
        assertFalse(q.busy)               // idle until the caller starts c
        assertEquals("c", q.resubmit("c"))
        assertTrue(q.busy)
        assertNull(q.done())
        assertFalse(q.busy)
        assertEquals("d", q.submit("d", "speech", 9_000))
    }

    /**
     * The answer arrives with a look waiting, and the user talks over the answer, so the
     * "start the next one after speaking" step is dropped. The queue must not stay busy:
     * it did, and every later look was queued and never sent (review 2026-10-29).
     */
    @Test
    fun aDroppedHandOffDoesNotLeaveTheQueueBusy() {
        val q = LookQueue<String>()
        assertEquals("a", q.submit("a", "speech", 0))
        assertNull(q.submit("tap", "tap", 1_000))
        assertEquals("tap", q.done())     // handed off, then thrown away by a barge-in
        assertFalse(q.busy)
        assertEquals("b", q.submit("b", "speech", 5_000))
    }

    @Test
    fun aResubmitWhileAnotherIsInFlightWaits() {
        val q = LookQueue<String>()
        q.submit("a", "speech", 0)
        assertNull(q.resubmit("x"))
        assertEquals("x", q.done())
    }

    @Test
    fun theSameTriggerTwiceInAMomentCountsOnce() {
        val q = LookQueue<String>(minGapMs = 800)
        assertEquals("a", q.submit("a", "tap", 0))
        q.done()
        assertNull(q.submit("a2", "tap", 300))    // double tap
        assertFalse(q.busy)
        assertEquals("b", q.submit("b", "speech", 400))   // a different trigger goes through
        q.done()
        assertEquals("c", q.submit("c", "tap", 1_000))
    }

    @Test
    fun clearDropsEverything() {
        val q = LookQueue<String>()
        q.submit("a", "x", 0); q.submit("b", "y", 1)
        q.clear()
        assertFalse(q.busy)
        assertNull(q.done())
    }
}

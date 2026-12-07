package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeRearmTest {
    @Test fun backoffSteps() {
        val steps = listOf(0, 1, 2, 3, 4, 10).map { WakeRearm.backoffMs(it) }
        assertEquals(listOf(2_000L, 5_000L, 15_000L, 30_000L, 30_000L, 30_000L), steps)
        assertEquals(2_000L, WakeRearm.backoffMs(-1))
    }

    @Test fun errorCallbackBacksOffAndCounts() {
        val r = WakeRearm()
        assertEquals(2_000L, r.delayAfterError())
        assertEquals(5_000L, r.delayAfterError())
        assertEquals(15_000L, r.delayAfterError())
        assertEquals(30_000L, r.delayAfterError())
        assertEquals(4, r.attempts())
    }

    @Test fun healthyListenerNeverRearms() {
        val r = WakeRearm()
        for (t in 0..120) assertFalse(r.shouldRearm(t * 1_000L, expected = true, listening = true))
    }

    @Test fun notExpectedNeverRearms() {
        val r = WakeRearm()
        for (t in 0..60) assertFalse(r.shouldRearm(t * 1_000L, expected = false, listening = false))
    }

    @Test fun deadListenerIsRestartedAfterTheGrace() {
        val r = WakeRearm()
        assertFalse(r.shouldRearm(1_000L, true, false))   // first sighting
        assertFalse(r.shouldRearm(5_900L, true, false))   // 4.9 s: still inside the 5 s grace
        assertTrue(r.shouldRearm(6_000L, true, false))
        assertEquals(1, r.attempts())
    }

    @Test fun repeatedFailuresBackOff() {
        val r = WakeRearm()
        r.shouldRearm(0L, true, false)
        assertTrue(r.shouldRearm(5_000L, true, false))      // attempt 1 after the 5 s grace
        assertFalse(r.shouldRearm(9_999L, true, false))
        assertTrue(r.shouldRearm(10_000L, true, false))     // attempt 2 after 5 s
        assertFalse(r.shouldRearm(24_999L, true, false))    // now 15 s
        assertTrue(r.shouldRearm(25_000L, true, false))
        assertFalse(r.shouldRearm(54_999L, true, false))    // then 30 s
        assertTrue(r.shouldRearm(55_000L, true, false))
    }

    @Test fun aMinuteOfHealthyListeningStartsTheBackoffOver() {
        val r = WakeRearm()
        r.delayAfterError(); r.delayAfterError()
        assertEquals(2, r.attempts())
        r.shouldRearm(0L, true, true)
        r.shouldRearm(60_000L, true, true)
        assertEquals(0, r.attempts())
    }

    @Test fun aBriefStopDuringAConversationDoesNotCountAgainstTheGrace() {
        val r = WakeRearm()
        r.shouldRearm(0L, true, false)
        r.shouldRearm(3_000L, false, false)     // a conversation opened: not expected
        assertFalse(r.shouldRearm(4_000L, true, false))   // the clock starts over
        assertFalse(r.shouldRearm(8_000L, true, false))
        assertTrue(r.shouldRearm(9_000L, true, false))
    }
}

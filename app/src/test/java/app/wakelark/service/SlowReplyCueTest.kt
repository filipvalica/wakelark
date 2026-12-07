package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SlowReplyCueTest {
    @Test
    fun theTickWaitsOutTheToneThenStartsAtOnce() {
        // A 120 ms "heard you" tone: the first tick lands just after it, not a second later.
        assertEquals(220L, SlowReplyCue.firstTickDelayMs(120L))
        // No tone played (cue volume 0, or "none"): only the breath.
        assertEquals(SlowReplyCue.GAP_MS, SlowReplyCue.firstTickDelayMs(0L))
        assertEquals(SlowReplyCue.GAP_MS, SlowReplyCue.firstTickDelayMs(-300L))
        assertTrue(SlowReplyCue.firstTickDelayMs(140L) < 1_000L)
    }

    @Test
    fun theTickIsLouderThanBefore() {
        assertTrue(SlowReplyCue.TICK_VOLUME > 0.3f)
        assertEquals(0.6f, SlowReplyCue.TICK_VOLUME, 0.0001f)
    }

    @Test
    fun stillWorkingIsSaidOnceWhenNothingHasComeBack() {
        assertEquals(6_000L, SlowReplyCue.STILL_WORKING_MS)
        assertTrue(SlowReplyCue.stillWorkingDue(turnActive = true, replyTextSeen = false, alreadySaid = false, held = false))
        // Text arrived: the reply speaks for itself.
        assertFalse(SlowReplyCue.stillWorkingDue(true, replyTextSeen = true, alreadySaid = false, held = false))
        // Once per turn.
        assertFalse(SlowReplyCue.stillWorkingDue(true, false, alreadySaid = true, held = false))
        // The turn ended or was cancelled.
        assertFalse(SlowReplyCue.stillWorkingDue(turnActive = false, replyTextSeen = false, alreadySaid = false, held = false))
        // Talked over: nothing is spoken until he is done.
        assertFalse(SlowReplyCue.stillWorkingDue(true, false, false, held = true))
    }

    @Test
    fun theLineHasNoEmDashAndEndsInAFullStop() {
        assertEquals("Still working on it.", SlowReplyCue.STILL_WORKING_LINE)
        assertFalse(SlowReplyCue.STILL_WORKING_LINE.contains('—'))
    }

    @Test
    fun stillWorkingLineFollowsCueStyle() {
        assertEquals(SlowReplyCue.STILL_WORKING_LINE, SlowReplyCue.stillWorkingLine(app.wakelark.settings.CueMode.SPOKEN))
        assertEquals(null, SlowReplyCue.stillWorkingLine(app.wakelark.settings.CueMode.TONES))
        assertEquals(null, SlowReplyCue.stillWorkingLine(app.wakelark.settings.CueMode.OFF))
    }
}

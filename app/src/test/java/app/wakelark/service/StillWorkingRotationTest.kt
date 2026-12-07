package app.wakelark.service

import app.wakelark.settings.CueMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StillWorkingRotationTest {
    @Test fun thereAreSixDistinctShortPhrases() {
        val l = SlowReplyCue.STILL_WORKING_LINES
        assertEquals(6, l.size)
        assertEquals(6, l.toSet().size)
        assertEquals(SlowReplyCue.STILL_WORKING_LINE, l.first())
        for (p in l) {
            assertTrue(p, p.endsWith("."))
            assertFalse(p, p.contains('—') || p.contains('–'))
            assertTrue(p, p.split(" ").size <= 4)
        }
    }

    @Test fun noPhraseComesTwiceInARowAndAllSixComeRound() {
        for (start in -3..9) {
            val r = SlowReplyCue.Rotation(start)
            val seq = List(25) { r.next() }
            for (i in 1 until seq.size) assertNotEquals("start $start at $i", seq[i - 1], seq[i])
            for (w in 0..seq.size - 6) assertEquals(6, seq.subList(w, w + 6).toSet().size)
        }
    }

    @Test fun onlySpokenCueStyleSaysIt() {
        val r = SlowReplyCue.Rotation(0)
        assertEquals(SlowReplyCue.STILL_WORKING_LINE, SlowReplyCue.stillWorkingLine(CueMode.SPOKEN, r))
        assertNull(SlowReplyCue.stillWorkingLine(CueMode.TONES, r))
        assertNull(SlowReplyCue.stillWorkingLine(CueMode.OFF, r))
        // A tone or off turn does not use up a phrase.
        assertEquals("One moment.", SlowReplyCue.stillWorkingLine(CueMode.SPOKEN, r))
    }
}

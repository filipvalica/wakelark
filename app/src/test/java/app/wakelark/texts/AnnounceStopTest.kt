package app.wakelark.texts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnnounceStopTest {
    @Test
    fun shortStopWordsStop() {
        for (said in listOf("no", "No.", "nope", "stop", "Stop it", "not now", "never mind", "skip it", "cancel", "enough", "no please", "that's enough", "stop reading")) {
            assertTrue(said, AnnounceStop.isStop(said))
        }
    }

    @Test
    fun aSentenceThatMerelyStartsWithNoIsNotAStop() {
        for (said in listOf("no it's an automated message", "stop the timer and read it", "yes", "read it", "", "what time is it")) {
            assertFalse(said, AnnounceStop.isStop(said))
        }
    }

    @Test
    fun talkOverIsOnlyAllowedOverTheBodyOfAMessage() {
        for (s in TextReplyFlow.State.values()) assertEquals(s.name, s == TextReplyFlow.State.READ, AnnounceStop.talkOverAllowed(s))
    }
}

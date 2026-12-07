package app.wakelark.tts

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UtteranceTrackerTest {
    @Test fun nothingQueuedMeansDoneNow() = assertTrue(UtteranceTracker().markStreamComplete())

    @Test fun lastSentenceAlreadyFinishedMeansDoneNow() {
        val t = UtteranceTracker()
        t.queued("a"); t.completed("a")
        assertTrue(t.markStreamComplete())
    }

    @Test fun lastSentenceStillPlayingFiresWhenItCompletes() {
        val t = UtteranceTracker()
        t.queued("a"); t.queued("b")
        assertFalse(t.markStreamComplete())
        assertFalse(t.completed("a"))
        assertTrue(t.completed("b"))
        assertFalse(t.completed("b"))   // only once
    }

    @Test fun anInterruptedReplyDoesNotDecideTheNextOne() {
        val t = UtteranceTracker()
        t.queued("old1"); t.queued("old2")     // barge-in: old2 never completes
        t.reset()                                // stop()
        t.queued("new1")
        t.completed("new1")
        assertTrue(t.markStreamComplete())
    }

    @Test fun withoutAResetAStaleIdHangsAReplyWhoseSentencesWereAllSkipped() {
        val t = UtteranceTracker()
        t.queued("old1")                          // cut by a barge-in, never completes
        // the next reply was only links: nothing queued, nothing completed
        assertFalse(t.markStreamComplete())       // armed on "old1": done would never fire
        val fixed = UtteranceTracker()
        fixed.queued("old1"); fixed.reset()
        assertTrue(fixed.markStreamComplete())
    }

    @Test fun aRejectedSentenceIsTakenBackSoTheEndDoesNotWaitForIt() {
        val t = UtteranceTracker()
        t.queued("a"); t.completed("a")
        t.queued("b")
        t.rejected("b", newLast = "a")
        assertTrue(t.markStreamComplete())
    }

    @Test fun aRejectedOnlySentenceMeansDoneNow() {
        val t = UtteranceTracker()
        t.queued("a")
        t.rejected("a", newLast = null)
        assertTrue(t.markStreamComplete())
    }

    @Test fun rejectingAnEarlierSentenceKeepsTheLastOne() {
        val t = UtteranceTracker()
        t.queued("a"); t.queued("b")
        t.rejected("a", newLast = "b")
        assertFalse(t.markStreamComplete())
        assertTrue(t.completed("b"))
    }

    @Test fun aSingleSpeakEndsOnItsOwnId() {
        val t = UtteranceTracker()
        t.reset(); t.setFinal("x_1")
        assertFalse(t.completed("x_p1"))
        assertTrue(t.completed("x_1"))
    }

    @Test fun aFailedFinalFiresDone() {
        val t = UtteranceTracker()
        t.setFinal("x")
        assertTrue(t.failed("x"))
        assertFalse(t.failed("x"))
    }

    @Test fun clearFinalDisarms() {
        val t = UtteranceTracker()
        t.setFinal("x")
        t.clearFinal()
        assertFalse(t.completed("x"))
    }
}

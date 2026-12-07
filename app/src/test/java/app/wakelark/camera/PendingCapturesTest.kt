package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingCapturesTest {
    /**
     * v39 review (2026-10-29): "take a photo" posted to the camera screen, the screen closed
     * before the shot ran, and the answer never came, so the service stayed mid-turn.
     */
    @Test
    fun aScreenClosedBeforeTheShotStillAnswersEveryCapture() {
        val p = PendingCaptures<String>()
        val got = mutableListOf<String?>()
        val first = p.track { got += "first:$it" }
        p.track { got += "second:$it" }
        first("saved")
        assertEquals(1, p.size)
        p.failAll()
        assertEquals(listOf<String?>("first:saved", "second:null"), got)
        assertEquals(0, p.size)
    }

    @Test
    fun eachCaptureAnswersOnceWhateverComesLate() {
        val p = PendingCaptures<String>()
        val got = mutableListOf<String?>()
        val done = p.track { got += it }
        p.failAll()
        done("saved")                    // CameraX answering after the screen went
        done(null)
        p.failAll()
        assertEquals(listOf<String?>(null), got)
    }

    @Test
    fun nothingPendingMeansNothingToAnswer() {
        val p = PendingCaptures<String>()
        var calls = 0
        p.track { calls++ }("saved")
        p.failAll()
        assertEquals(1, calls)
    }

    @Test
    fun theTimeoutAndTheRealAnswerRaceAndOnlyOneWins() {
        val got = mutableListOf<String?>()
        val once = OnceCallback<String> { got += it }
        assertTrue(once.complete("saved"))
        assertFalse(once.complete(null))  // the timeout firing afterwards
        assertEquals(listOf<String?>("saved"), got)

        val late = OnceCallback<String> { got += it }
        assertTrue(late.complete(null))   // timed out first
        assertFalse(late.complete("saved"))
        assertEquals(listOf("saved", null), got)
    }
}

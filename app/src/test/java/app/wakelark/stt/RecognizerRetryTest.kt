package app.wakelark.stt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognizerRetryTest {
    private val far = Long.MAX_VALUE

    @Test fun aClientErrorIsRetriedAfterASecondThenFiveThenItGivesUp() {
        assertEquals(RecognizerRetry.Action.Retry(1_000L), RecognizerRetry.next(5, 0, far))
        assertEquals(RecognizerRetry.Action.Retry(5_000L), RecognizerRetry.next(5, 1, far))
        assertEquals(RecognizerRetry.Action.GiveUp, RecognizerRetry.next(5, 2, far))
    }

    @Test fun theOtherRecognizerFailuresFollowTheSameTable() {
        for (code in listOf(3, 8, 11)) {
            assertTrue("code $code", RecognizerRetry.handles(code))
            assertEquals(RecognizerRetry.Action.Retry(1_000L), RecognizerRetry.next(code, 0, far))
        }
    }

    @Test fun networkErrorsAreNotMine() {
        for (code in listOf(1, 2, 4)) assertEquals(RecognizerRetry.Action.NotMine, RecognizerRetry.next(code, 0, 0L))
    }

    @Test fun noSpeechRightAfterTheAppsOwnActionIsARelisten() {
        assertEquals(RecognizerRetry.Action.Retry(300L), RecognizerRetry.next(7, 0, 500L))
        assertEquals(RecognizerRetry.Action.Retry(300L), RecognizerRetry.next(6, 1, RecognizerRetry.OWN_ACTION_WINDOW_MS))
        assertEquals(RecognizerRetry.Action.GiveUp, RecognizerRetry.next(7, RecognizerRetry.MAX_RELISTENS, 500L))
    }

    @Test fun noSpeechLongAfterAnActionIsTheNormalEnd() {
        assertEquals(RecognizerRetry.Action.NotMine, RecognizerRetry.next(7, 0, RecognizerRetry.OWN_ACTION_WINDOW_MS + 1))
        assertEquals(RecognizerRetry.Action.NotMine, RecognizerRetry.next(6, 0, far))
    }

    @Test fun anUnknownCodeIsNotMine() = assertEquals(RecognizerRetry.Action.NotMine, RecognizerRetry.next(9, 0, 0L))

    @Test fun theDelaysAreTheOnesTheCardSays() {
        assertEquals(1_000L, RecognizerRetry.FIRST_RETRY_MS)
        assertEquals(5_000L, RecognizerRetry.SECOND_RETRY_MS)
    }

    @Test fun theLogLine() = assertEquals("recognizer error 5 — listening again in 1000ms (retry 1)", RecognizerRetry.logLine(5, 0, 1000L))
}

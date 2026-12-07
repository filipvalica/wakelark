package app.wakelark.stt

import app.wakelark.stt.SttRetryPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SttRetryPolicyTest {
    @Test fun otherErrorsAreNotHandledHere() {
        for (code in listOf(3, 5, 6, 7, 8, 9, 11)) assertEquals(Action.NotMine, SttRetryPolicy.next(code, "hello", 0, 0))
    }

    @Test fun wordsAlreadyHeardAreKept() {
        for (code in listOf(1, 2, 4)) {
            assertEquals(Action.DeliverPartial("set the volume to"), SttRetryPolicy.next(code, "  set the volume to ", 0, 0))
            // also after retries: whatever was heard in the last try is sent
            assertEquals(Action.DeliverPartial("hello"), SttRetryPolicy.next(code, "hello", 2, 12_000))
        }
    }

    @Test fun noWordsRetriesAtOneSecondThenThreeSecondsOffline() {
        assertEquals(Action.Retry(1_000L, offline = false), SttRetryPolicy.next(2, null, 0, 0))
        assertEquals(Action.Retry(1_000L, offline = false), SttRetryPolicy.next(2, "   ", 0, 0))
        assertEquals(Action.Retry(3_000L, offline = true), SttRetryPolicy.next(2, "", 1, 2_500))
    }

    @Test fun givesUpAfterTheSecondRetryOrTenSeconds() {
        assertEquals(Action.GiveUp, SttRetryPolicy.next(2, null, 2, 7_000))
        assertEquals(Action.GiveUp, SttRetryPolicy.next(2, null, 1, 10_000))
        assertEquals(Action.GiveUp, SttRetryPolicy.next(4, null, 0, 10_001))
    }

    @Test fun theGiveUpLineIsPlain() {
        // v51 17:31:41 and 16:48:48 code 2: the existing spoken line is the one plain sentence.
        assertEquals("I can't reach speech recognition. Check the connection.", SttErrorLine.forCode(2))
        assertTrue(SttRetryPolicy.handles(1) && SttRetryPolicy.handles(2) && SttRetryPolicy.handles(4) && !SttRetryPolicy.handles(5))
    }
}

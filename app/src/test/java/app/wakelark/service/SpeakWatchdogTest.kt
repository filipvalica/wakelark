package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakWatchdogTest {
    private fun idle(
        voiceActive: Boolean = true, turn: Boolean = true, speaking: Boolean = false, listening: Boolean = false,
        stream: Boolean = false, job: Boolean = false, starting: Boolean = false,
    ) = SpeakWatchdog.idleNow(voiceActive, turn, speaking, listening, stream, job, starting)

    @Test fun aTurnWithNothingBehindItIsIdle() = assertTrue(idle())

    @Test fun anythingBehindTheTurnMakesItNotIdle() {
        assertFalse(idle(speaking = true))
        assertFalse(idle(listening = true))
        assertFalse(idle(stream = true))
        assertFalse(idle(job = true))
        assertFalse(idle(starting = true))
    }

    @Test fun noTurnOrNoConversationIsNotThisGuardsBusiness() {
        assertFalse(idle(turn = false))
        assertFalse(idle(voiceActive = false))
    }

    @Test fun firesOnlyAfterThirtySecondsOfIt() {
        var since = SpeakWatchdog.track(true, 0L, 1_000L)
        assertEquals(1_000L, since)
        assertFalse(SpeakWatchdog.stuck(since, 30_999L))
        assertTrue(SpeakWatchdog.stuck(since, 31_000L))
        since = SpeakWatchdog.track(false, since, 40_000L)
        assertEquals(0L, since)
        assertFalse(SpeakWatchdog.stuck(since, 90_000L))
    }

    @Test fun sustainedIdleKeepsItsFirstTimestamp() {
        val first = SpeakWatchdog.track(true, 0L, 5_000L)
        assertEquals(5_000L, SpeakWatchdog.track(true, first, 9_000L))
    }
}

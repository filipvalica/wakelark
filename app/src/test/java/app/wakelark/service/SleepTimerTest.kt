package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Test

class SleepTimerTest {
    private val min = 60_000L

    @Test fun waitsOutTheRestOfTheTimeFromTheLastWake() {
        assertEquals(SleepTimer.Next.Wait(45 * min), SleepTimer.next(nowMs = 15 * min, fromMs = 0L, minutes = 60, busy = false))
    }

    @Test fun turnsOffWhenTheTimeIsUpAndNothingIsRunning() {
        assertEquals(SleepTimer.Next.TurnOff, SleepTimer.next(nowMs = 60 * min, fromMs = 0L, minutes = 60, busy = false))
    }

    @Test fun aConversationOrCallPushesItBackAMinute() {
        assertEquals(SleepTimer.Next.Wait(SleepTimer.BUSY_RETRY_MS), SleepTimer.next(nowMs = 90 * min, fromMs = 0L, minutes = 60, busy = true))
    }

    @Test fun aStartAfterNowCountsFromNow() {
        // A reboot resets elapsed realtime below the stored start.
        assertEquals(SleepTimer.Next.Wait(60 * min), SleepTimer.next(nowMs = 5 * min, fromMs = 500 * min, minutes = 60, busy = false))
    }

    @Test fun theRangeIs15MinutesTo24HoursWithNoOff() {
        assertEquals(15, SleepTimer.clamp(0))
        assertEquals(1440, SleepTimer.clamp(5000))
        assertEquals(SleepTimer.Next.Wait(15 * min), SleepTimer.next(0L, 0L, minutes = 1, busy = false))
    }

    @Test fun spokenAndShortForms() {
        assertEquals("1 hour 30 minutes", app.wakelark.timers.TimerCommand.spoken(90 * min))
        assertEquals("24 hours", app.wakelark.timers.TimerCommand.spoken(1440 * min))
        assertEquals("1 h 30 min", SleepTimer.short(90))
        assertEquals("15 min", SleepTimer.short(15))
        assertEquals("2 h", SleepTimer.short(120))
    }
}

package app.wakelark.alarms

import app.wakelark.alarms.AlarmsList.Kind
import app.wakelark.timers.StopwatchManager
import app.wakelark.timers.TimerManager.Timer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class AlarmsListTest {
    private val zone = ZoneId.of("UTC")
    private val now = LocalDateTime.of(2026, 10, 30, 21, 0)
    private val nowMs = now.atZone(zone).toInstant().toEpochMilli()
    private fun ms(dt: LocalDateTime) = dt.atZone(zone).toInstant().toEpochMilli()
    private fun rows(timers: List<Timer>, sw: StopwatchManager.State = StopwatchManager.State()) = AlarmsList.rows(timers, sw, nowMs, zone)

    @Test
    fun clockFace() {
        val table = listOf(0L to "0:00", 1L to "0:01", 999L to "0:01", 1000L to "0:01", 59_000L to "0:59", 60_000L to "1:00", 754_000L to "12:34",
            3_600_000L to "1:00:00", 3_723_000L to "1:02:03", -5000L to "0:00")
        for ((v, s) in table) assertEquals("$v", s, AlarmsList.clockFace(v))
    }

    @Test
    fun anEmptyPhoneHasNoRows() {
        assertTrue(rows(emptyList()).isEmpty())
        assertEquals("No alarms or timers", AlarmsList.EMPTY_LINE)
    }

    @Test
    fun eachKindGetsItsOwnRowTypeTitleAndTime() {
        val sixTomorrow = ms(LocalDateTime.of(2026, 10, 31, 6, 0))
        val timers = listOf(
            Timer(1, "pasta", nowMs + 754_000L, 900_000L),
            Timer(2, null, nowMs + 3_723_000L, 3_723_000L),
            Timer(3, null, sixTomorrow, 0L, alarm = true),
            Timer(4, "Gym", ms(LocalDateTime.of(2026, 10, 30, 23, 30)), 0L, alarm = true),
            Timer(5, "call Sam", ms(LocalDateTime.of(2026, 10, 31, 17, 0)), 0L, remind = true),
        )
        val r = rows(timers)
        // sorted by when they end: pasta, timer 2, Gym alarm, 6 AM alarm, reminder
        assertEquals(listOf("timer:1", "timer:2", "alarm:4", "alarm:3", "reminder:5"), r.map { it.key })
        assertEquals(listOf(Kind.TIMER, Kind.TIMER, Kind.ALARM, Kind.ALARM, Kind.REMINDER), r.map { it.kind })
        assertEquals(listOf("pasta", "Timer 2", "Gym", "Alarm", "Reminder: call Sam"), r.map { it.title })
        assertEquals(listOf("12:34 left", "1:02:03 left", "11:30 PM today", "6 AM tomorrow", "5 PM tomorrow"), r.map { it.detail })
        assertEquals(listOf(1, 2, 4, 3, 5), r.map { it.timerId })
    }

    @Test
    fun theDetailChangesEverySecondAndTheKeyDoesNot() {
        val t = Timer(1, "pasta", nowMs + 90_000L, 90_000L)
        val a = AlarmsList.rows(listOf(t), StopwatchManager.State(), nowMs, zone)[0]
        val b = AlarmsList.rows(listOf(t), StopwatchManager.State(), nowMs + 1000L, zone)[0]
        assertEquals(a.key, b.key)
        assertEquals("1:30 left", a.detail)
        assertEquals("1:29 left", b.detail)
    }

    @Test
    fun theStopwatchRowRunsStoppedOrIsAbsent() {
        assertTrue(rows(emptyList()).none { it.kind == Kind.STOPWATCH })
        val running = rows(emptyList(), StopwatchManager.State(startedAt = nowMs - 125_000L))[0]
        assertEquals(Kind.STOPWATCH, running.kind)
        assertEquals("2:05", running.detail)
        assertTrue(running.running)
        assertEquals(null, running.timerId)
        val withLaps = rows(emptyList(), StopwatchManager.State(startedAt = nowMs - 61_500L, laps = listOf(30_000L)))[0]
        assertEquals("1:01, 1 lap", withLaps.detail)
        val stopped = rows(emptyList(), StopwatchManager.State(stoppedElapsedMs = 3_723_000L, laps = listOf(1000L, 2000L)))[0]
        assertEquals("Stopped at 1:02:03, 2 laps", stopped.detail)
        assertFalse(stopped.running)
        // The stopwatch comes first, then the rest.
        val both = rows(listOf(Timer(1, "tea", nowMs + 60_000L, 60_000L)), StopwatchManager.State(startedAt = nowMs - 1000L))
        assertEquals(listOf("stopwatch", "timer:1"), both.map { it.key })
    }

    @Test
    fun aStopwatchPastItsDayLimitReadsAsStopped() {
        val sw = StopwatchManager.State(startedAt = nowMs - 90_000_000L)
        val r = rows(emptyList(), sw)[0]
        assertFalse(r.running)
        assertEquals("Stopped at 24:00:00", r.detail)
    }

    @Test
    fun theDeleteDescriptionsNameTheThing() {
        val r = rows(listOf(Timer(3, null, ms(LocalDateTime.of(2026, 10, 31, 6, 0)), 0L, alarm = true), Timer(1, "pasta", nowMs + 60_000L, 60_000L),
            Timer(5, "call Sam", ms(LocalDateTime.of(2026, 10, 31, 17, 0)), 0L, remind = true)))
        assertEquals(listOf("Delete timer pasta", "Delete alarm Alarm, 6 AM tomorrow", "Delete reminder: call Sam, 5 PM tomorrow"), r.map { AlarmsList.deleteDescription(it) })
        assertEquals("Clear the stopwatch", AlarmsList.deleteDescription(AlarmsList.Row("stopwatch", Kind.STOPWATCH, null, "Stopwatch", "0:01")))
    }

    @Test
    fun noRowComesFromAnotherAppAndNoneIsThePhonesNextAlarm() {
        // The list is built from TimerManager timers and the stopwatch only: its signature takes nothing else.
        val src = java.io.File("src/main/java/app/wakelark/alarms/AlarmsList.kt").readText()
        assertFalse(src.contains("nextAlarmClock"))
        val act = java.io.File("src/main/java/app/wakelark/ui/AlarmsTimersActivity.kt").readText()
        assertFalse(act.contains("nextAlarmClock") || act.contains("AlarmManager"))
    }
}

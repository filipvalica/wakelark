package app.wakelark.alarms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class AlarmReplyTest {
    private val zone = ZoneId.of("UTC")
    private val now = LocalDateTime.of(2026, 10, 30, 21, 0)
    private fun ms(dt: LocalDateTime) = dt.atZone(zone).toInstant().toEpochMilli()
    private val sixTomorrow = LocalDateTime.of(2026, 10, 31, 6, 0)

    @Test
    fun setLineSaysAmOrPm() {
        assertEquals("Alarm set for 6 AM tomorrow.", AlarmReply.setLine(sixTomorrow, now))
        assertEquals("Alarm set for 11:30 PM.", AlarmReply.setLine(LocalDateTime.of(2026, 10, 30, 23, 30), now))
    }

    @Test
    fun aListSaysTheDayEvenForToday() {
        assertEquals("11:30 PM today", AlarmTime.listed(LocalDateTime.of(2026, 10, 30, 23, 30), now))
        assertEquals("6 AM tomorrow", AlarmTime.listed(sixTomorrow, now))
    }

    @Test
    fun delayCountsRealTimeAcrossTheFallBackChange() {
        val chicago = ZoneId.of("America/Chicago")
        // Saturday 10 pm, DST ends Sunday 02:00: 06:00 is nine real hours away, not eight.
        val sat = LocalDateTime.of(2026, 10, 31, 22, 0)
        val nowMs = sat.atZone(chicago).toInstant().toEpochMilli()
        assertEquals(9 * 3_600_000L, AlarmReply.delayMs(LocalDateTime.of(2026, 11, 1, 6, 0), chicago, nowMs))
    }

    @Test
    fun delayCountsRealTimeAcrossTheSpringForwardChange() {
        val chicago = ZoneId.of("America/Chicago")
        // Saturday 10 pm, DST starts Sunday 02:00: 06:00 is seven real hours away, not eight.
        val sat = LocalDateTime.of(2027, 3, 13, 22, 0)
        val nowMs = sat.atZone(chicago).toInstant().toEpochMilli()
        assertEquals(7 * 3_600_000L, AlarmReply.delayMs(LocalDateTime.of(2027, 3, 14, 6, 0), chicago, nowMs))
    }

    @Test
    fun delayWithoutATransitionAndTheFloor() {
        val nowMs = ms(now)
        assertEquals(9 * 3_600_000L, AlarmReply.delayMs(sixTomorrow, zone, nowMs))
        assertEquals(1000L, AlarmReply.delayMs(now.minusMinutes(5), zone, nowMs))
    }

    private fun own(id: Int, at: LocalDateTime) = AlarmReply.Own(id, at)
    private fun cancel(cmd: AlarmCommand.Cancel, o: List<AlarmReply.Own>) = AlarmReply.cancel(cmd, o, now)
    private fun ok(line: String) = app.wakelark.service.DirectiveResult.okOf(line)

    @Test
    fun queryListsWakelarksOwnAlarmsOnly() {
        assertEquals("No alarm is set in Wakelark. Alarms set in the Clock app are managed there.", AlarmReply.query(emptyList(), now))
        assertEquals("You have one alarm, at 6 AM tomorrow.", AlarmReply.query(listOf(own(1, sixTomorrow)), now))
        val three = listOf(own(1, LocalDateTime.of(2026, 10, 31, 7, 0)), own(2, sixTomorrow), own(3, LocalDateTime.of(2026, 10, 30, 23, 30)))
        assertEquals("You have 3 alarms: 11:30 PM today, 6 AM tomorrow and 7 AM tomorrow.", AlarmReply.query(three, now))
        val two = listOf(own(1, LocalDateTime.of(2026, 11, 2, 12, 0)), own(2, sixTomorrow))
        assertEquals("You have 2 alarms: 6 AM tomorrow and noon on Monday.", AlarmReply.query(two, now))
        // The list is a success; the "Clock app" note is not a failure.
        assertTrue(ok(AlarmReply.query(emptyList(), now)))
    }

    @Test
    fun cancelByTimeTable() {
        val elevenPmToday = LocalDateTime.of(2026, 10, 30, 23, 0)
        val pm2Tomorrow = LocalDateTime.of(2026, 10, 31, 14, 0)
        val pm2Sunday = LocalDateTime.of(2026, 11, 1, 14, 0)
        val six = sixTomorrow
        val all = listOf(own(1, six), own(2, pm2Tomorrow), own(3, pm2Sunday), own(4, elevenPmToday))
        // command, expected ids, expected line, ok flag
        data class Row(val cmd: AlarmCommand.Cancel, val ids: List<Int>, val line: String, val ok: Boolean)
        val tomorrow = now.toLocalDate().plusDays(1)
        val table = listOf(
            Row(AlarmCommand.Cancel(LocalTime.of(14, 0), true, false, tomorrow), listOf(2), "Turned off your 2 PM tomorrow alarm.", true),
            Row(AlarmCommand.Cancel(LocalTime.of(14, 0), true, false), listOf(2), "Turned off your 2 PM tomorrow alarm. One more at that time is still set.", true),
            Row(AlarmCommand.Cancel(LocalTime.of(14, 0), true, true), listOf(2, 3), "Turned off 2 alarms.", true),
            Row(AlarmCommand.Cancel(LocalTime.of(6, 0), false, false), listOf(1), "Turned off your 6 AM tomorrow alarm.", true),
            Row(AlarmCommand.Cancel(null, false, false), listOf(4), "Turned off your 11 PM alarm.", true),
            Row(AlarmCommand.Cancel(null, false, true), listOf(1, 2, 3, 4), "Turned off 4 alarms.", true),
            Row(AlarmCommand.Cancel(null, false, true, tomorrow), listOf(1, 2), "Turned off 2 alarms.", true),
            Row(AlarmCommand.Cancel(null, false, false, tomorrow), listOf(1), "Turned off your 6 AM tomorrow alarm.", true),
            // not Wakelark's: plain, and a failure in the result log
            Row(AlarmCommand.Cancel(LocalTime.of(7, 0), true, false), emptyList(),
                "I don't have a 7 AM alarm. It is not one of Wakelark's alarms; alarms set in the Clock app are managed there.", false),
            Row(AlarmCommand.Cancel(LocalTime.of(14, 0), true, false, now.toLocalDate()), emptyList(),
                "I don't have a 2 PM alarm today. It is not one of Wakelark's alarms; alarms set in the Clock app are managed there.", false),
            Row(AlarmCommand.Cancel(LocalTime.of(14, 30), true, false, tomorrow), emptyList(),
                "I don't have a 2:30 PM alarm tomorrow. It is not one of Wakelark's alarms; alarms set in the Clock app are managed there.", false),
            Row(AlarmCommand.Cancel(LocalTime.of(14, 0), true, false, now.toLocalDate().plusDays(5)), emptyList(),
                "I don't have a 2 PM alarm on Wednesday. It is not one of Wakelark's alarms; alarms set in the Clock app are managed there.", false),
        )
        for (r in table) {
            val p = cancel(r.cmd, all)
            assertEquals("${r.cmd}", r.ids, p.cancelOwn.map { it.id }.sorted())
            assertEquals("${r.cmd}", r.line, p.say)
            assertEquals("${r.cmd} ok flag", r.ok, ok(p.say))
            assertFalse(p.say.contains('\u2014'))
        }
    }

    @Test
    fun cancelWithNothingSetIsHonest() {
        val none = emptyList<AlarmReply.Own>()
        assertEquals("I don't have an alarm set in Wakelark. Alarms set in the Clock app are managed there.", cancel(AlarmCommand.Cancel(null, false, false), none).say)
        assertFalse(ok(cancel(AlarmCommand.Cancel(null, false, false), none).say))
        // "Delete all alarms" with none: the end state asked for is true, so not a failure.
        assertEquals("No alarm is set in Wakelark. Alarms set in the Clock app are managed there.", cancel(AlarmCommand.Cancel(null, false, true), none).say)
        assertTrue(ok(cancel(AlarmCommand.Cancel(null, false, true), none).say))
        assertEquals("No alarm is set in Wakelark for tomorrow. Alarms set in the Clock app are managed there.",
            cancel(AlarmCommand.Cancel(null, false, true, now.toLocalDate().plusDays(1)), none).say)
        assertTrue(cancel(AlarmCommand.Cancel(LocalTime.of(7, 0), true, false), none).cancelOwn.isEmpty())
    }

    @Test
    fun aBareHourMatchesEitherHalf() {
        val pm = listOf(own(3, LocalDateTime.of(2026, 10, 30, 18, 0)))
        assertEquals(listOf(3), cancel(AlarmCommand.Cancel(LocalTime.of(6, 0), false, false), pm).cancelOwn.map { it.id })
        assertTrue(cancel(AlarmCommand.Cancel(LocalTime.of(6, 0), true, false), pm).cancelOwn.isEmpty())
        assertEquals("I don't have a 6 o'clock alarm. It is not one of Wakelark's alarms; alarms set in the Clock app are managed there.",
            cancel(AlarmCommand.Cancel(LocalTime.of(6, 0), false, false), emptyList()).say)
    }

    @Test
    fun theLinesNeverTouchTheClockApp() {
        // No result of the alarm replies tells the user to open the Clock app to do something (that path is gone).
        val lines = listOf(AlarmReply.query(emptyList(), now), AlarmReply.setLine(sixTomorrow, now), AlarmReply.silentLine(sixTomorrow, now),
            cancel(AlarmCommand.Cancel(LocalTime.of(7, 0), true, false), emptyList()).say, AlarmReply.PAST_LINE, AlarmReply.SET_FAILED_LINE)
        for (l in lines) assertFalse(l, l.startsWith("Open the Clock app"))
    }

    @Test
    fun setLineAndItsFailures() {
        assertTrue(ok(AlarmReply.setLine(sixTomorrow, now)))
        assertFalse("a silent alarm is not a set alarm", ok(AlarmReply.silentLine(sixTomorrow, now)))
        assertEquals("I couldn't make sure the 6 AM tomorrow alarm will ring: notifications are off for Wakelark. Turn them on in the phone's settings.", AlarmReply.silentLine(sixTomorrow, now))
        assertFalse(ok(AlarmReply.SET_FAILED_LINE))
        assertFalse(AlarmReply.setLine(sixTomorrow, now).contains("Clock"))
    }

    @Test
    fun noScreenLineKeepsTheSetLineAndSaysWhyThereIsNoRingScreen() {
        val line = AlarmReply.noScreenLine(sixTomorrow, now)
        assertTrue(line.startsWith(AlarmReply.setLine(sixTomorrow, now)))
        assertTrue(line.contains("Snooze and Stop"))
        assertFalse("no em dash in a spoken line", line.contains('\u2014'))
        assertTrue("an alarm that will ring is still a set alarm", ok(line))
    }

    @Test
    fun aSecondDeleteOfAnAlarmWakelarkTurnedOffSaysItIsAlreadyOff() {
        // Car test 2026-11-22 15:25:31: it said "It is not one of Wakelark's alarms".
        val at = LocalDateTime.of(2026, 10, 31, 15, 21)
        val plan = AlarmReply.cancel(AlarmCommand.Cancel(java.time.LocalTime.of(15, 21), false, false), emptyList(), now, listOf(at))
        assertEquals("Your alarm for 3:21 PM tomorrow is already off.", plan.say)
        assertTrue(ok(plan.say))
        assertTrue(plan.cancelOwn.isEmpty())
        // Never turned off here: still the Clock app line.
        assertTrue(AlarmReply.cancel(AlarmCommand.Cancel(java.time.LocalTime.of(15, 22), false, false), emptyList(), now, listOf(at)).say.contains("Clock app"))
    }

    @Test
    fun aNamedTimeTurnsOffEveryCopyOfThatAlarmAndASecondSetIsRefused() {
        // Rig 2026-11-23 15:37: five 6:47s left by earlier runs, and the delete asked which one.
        val dupes = listOf(own(1, sixTomorrow), own(2, sixTomorrow), own(3, sixTomorrow), own(4, sixTomorrow.plusDays(1)))
        val plan = AlarmReply.cancel(AlarmCommand.Cancel(LocalTime.of(6, 0), false, false), dupes, now)
        assertEquals(listOf(1, 2, 3), plan.cancelOwn.map { it.id }.sorted())
        assertEquals("Turned off your 6 AM tomorrow alarm (it was set 3 times). One more at that time is still set.", plan.say)
        assertTrue(ok(plan.say))
        // Setting the same minute again does not add a copy; a minute later does.
        assertEquals(1, AlarmReply.alreadySet(sixTomorrow.plusSeconds(20), dupes)?.id)
        assertEquals(null, AlarmReply.alreadySet(sixTomorrow.plusMinutes(1), dupes))
        assertEquals("You already have an alarm for 6 AM tomorrow.", AlarmReply.alreadySetLine(sixTomorrow, now))
    }

    @Test
    fun justPassedLineOffersTomorrow() {
        assertEquals("That time just passed. Say set an alarm for tomorrow at 6 AM if you want it then.", AlarmReply.justPassedLine(java.time.LocalTime.of(6, 0)))
        assertEquals("That time just passed. Say set an alarm for tomorrow at 6:30 PM if you want it then.", AlarmReply.justPassedLine(java.time.LocalTime.of(18, 30)))
    }

    @Test
    fun aDeleteSaysDeletedAndTheAlarmIsGone() {
        val at = now.plusDays(1).withHour(1).withMinute(0)  // 2026-10-31 01:00 (tomorrow = the 31st, now is the 30th)
        val c = AlarmCommand.Cancel(LocalTime.of(1, 0), true, false).saying(true)
        val plan = AlarmReply.cancel(c, listOf(own(1, at)), now)
        assertEquals(listOf(1), plan.cancelOwn.map { it.id })
        assertEquals("Deleted your 1 AM tomorrow alarm.", plan.say)
        assertEquals("Deleted 2 alarms.", AlarmReply.cancel(AlarmCommand.Cancel(null, false, true).saying(true), listOf(own(1, at), own(2, at.plusDays(1))), now).say)
    }
}

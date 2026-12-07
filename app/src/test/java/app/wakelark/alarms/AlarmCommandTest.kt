package app.wakelark.alarms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime

class AlarmCommandTest {
    /** Friday 2026-10-30. */
    private fun at(h: Int, m: Int = 0) = LocalDateTime.of(2026, 10, 30, h, m)
    private fun set(text: String, now: LocalDateTime) = AlarmCommand.parse(text, now) as? AlarmCommand.Set

    @Test
    fun theNextOccurrenceRuleForABareHour() {
        // text, now, expected alarm (every row is a guessed half of day)
        val table = listOf(
            Triple("wake me up at 6", at(21), at(6).plusDays(1)),     // 9 pm: 6 AM tomorrow
            Triple("wake me up at 6", at(5), at(6)),                  // 5 am: 6 AM today
            Triple("wake me up at 6", at(6, 30), at(6).plusDays(1)),  // wake me: always the next AM
            Triple("wake me up at 6", at(15), at(6).plusDays(1)),     // 3 pm: 6 AM tomorrow, not 6 PM
            Triple("wake me at 6", at(3), at(6)),                     // 3 am: 6 AM today
            Triple("wake me up at 6:30", at(14), at(6, 30).plusDays(1)),
            Triple("set an alarm for 6", at(15), at(18)),             // "alarm for": next occurrence, 6 PM today
            Triple("set an alarm for 6", at(6, 30), at(18)),
            Triple("alarm for 6", at(13), at(18)),
            Triple("set an alarm for 6", at(23, 59), at(6).plusDays(1)),
            Triple("set an alarm for 12", at(9), at(12)),
            Triple("set an alarm for 12", at(13), at(0).plusDays(1)), // midnight, the next 12 o'clock
            Triple("alarm for 6:30", at(22), at(6, 30).plusDays(1)),
        )
        for ((text, now, expected) in table) {
            val c = set(text, now)
            assertEquals("$text @ $now", expected, c?.at)
            assertTrue("$text guessed", c!!.guessedHalfOfDay)
        }
    }

    @Test
    fun anExplicitHalfOfDayIsKept() {
        val table = listOf(
            "set an alarm for 6 am" to at(6),
            "set an alarm for 6:30 am" to at(6, 30),
            "set an alarm for 6 a.m." to at(6),
            "set an alarm for 6 pm" to at(18),
            "set an alarm for 6 PM" to at(18),
            "wake me up at 7:15 pm" to at(19, 15),
            "set an alarm for 18:30" to at(18, 30),
            "set an alarm for six thirty pm" to at(18, 30),
            "set an alarm for noon" to at(12),
            "set an alarm for 6 o'clock in the evening" to at(18),
            "set an alarm for 6 in the morning" to at(6),
        )
        for ((text, expected) in table) {
            val c = set(text, at(1))
            // on failure, show what the command parsed to instead of null
            assertEquals(text, expected, c?.at ?: AlarmCommand.parse(text, at(1)))
            assertEquals("$text not guessed", false, c?.guessedHalfOfDay)
        }
    }

    @Test
    fun aTimePassedTodayRollsToTomorrowWhenItIsNotExplicit() {
        assertEquals(at(6).plusDays(1), set("set an alarm for 6 am", at(7))?.at)
        assertEquals(at(6).plusDays(1), set("set an alarm for 6 am", at(6, 3))?.at)
        // "today" with a time that has gone is an error the user hears.
        assertEquals(AlarmCommand.Past, AlarmCommand.parse("set an alarm for 6 am today", at(7)))
    }

    @Test
    fun aTimeThatPassedMinutesAgoIsNotSilentlyMovedToTomorrow() {
        val just = AlarmCommand.JustPassed(LocalTime.of(6, 0))
        assertEquals(just, AlarmCommand.parse("set an alarm for 6 am", at(6, 0).plusSeconds(20)))
        assertEquals(just, AlarmCommand.parse("set an alarm for 6 am", at(6, 1)))
        assertEquals(just, AlarmCommand.parse("set an alarm for 6 am", at(6, 2)))
        assertEquals(just, AlarmCommand.parse("wake me up at 6", at(6, 1)))
        assertEquals(AlarmCommand.JustPassed(LocalTime.of(18, 0)), AlarmCommand.parse("set an alarm for 6:00 pm", at(18, 1)))
        // Said with no half of day, both readings have gone and the later one just passed.
        assertEquals(AlarmCommand.JustPassed(LocalTime.of(18, 0)), AlarmCommand.parse("set an alarm for 6", at(18, 1)))
        // Three minutes is a different time; an explicit tomorrow still sets tomorrow.
        assertEquals(at(6).plusDays(1), set("set an alarm for 6 am", at(6, 3))?.at)
        assertEquals(at(6).plusDays(1), set("set an alarm for 6 am tomorrow", at(6, 1))?.at)
        assertEquals(at(6, 5), set("set an alarm for 6:05 am", at(6, 3))?.at)
    }

    @Test
    fun laterDaysReadABareHourAsMorning() {
        assertEquals(at(7).plusDays(1), set("alarm for 7 tomorrow", at(21))?.at)
        assertEquals(at(7).plusDays(1), set("set an alarm for tomorrow at 7", at(21))?.at)
        assertEquals(at(6, 30).plusDays(1), set("wake me up tomorrow at 6:30", at(10))?.at)
        assertEquals(at(19).plusDays(1), set("set an alarm for 7 pm tomorrow", at(10))?.at)
        assertEquals(at(7).plusDays(1), set("wake me up tomorrow morning at 7", at(10))?.at)
        // Friday now: "monday at 6" is three days on.
        assertEquals(at(6).plusDays(3), set("wake me up on monday at 6", at(10))?.at)
        assertEquals(at(22), set("set an alarm for 10 tonight", at(10))?.at)
        assertEquals(at(0).plusDays(1), set("set an alarm for 12 tonight", at(10))?.at)
    }

    @Test
    fun relativeTimesBecomeAClockTime() {
        val now = LocalDateTime.of(2026, 10, 30, 22, 10, 40)
        assertEquals(LocalDateTime.of(2026, 10, 31, 6, 11), set("set an alarm in 8 hours", now)?.at)
        assertEquals(LocalDateTime.of(2026, 10, 30, 23, 41), set("wake me up in 90 minutes", now)?.at)
        assertEquals(LocalDateTime.of(2026, 10, 30, 22, 41), set("wake me up in half an hour", now)?.at)
        assertEquals(LocalDateTime.of(2026, 10, 30, 23, 41), set("set an alarm in an hour and a half", now)?.at)
        assertEquals(LocalDateTime.of(2026, 10, 31, 0, 41), set("set an alarm in 2 hours and 30 minutes", now)?.at)
        assertEquals(LocalDateTime.of(2026, 10, 31, 6, 11), set("alarm in eight hours", now)?.at)
        assertEquals(LocalDateTime.of(2026, 10, 31, 6, 11), set("set an alarm 8 hours from now", now)?.at)
        // "for" / "to" before a from-now duration (car 2026-11-22: "set the alarm for 1 minute from now" went to the assistant).
        assertEquals(LocalDateTime.of(2026, 10, 30, 22, 12), set("set an alarm for 1 minute from now", now)?.at)
        assertEquals(LocalDateTime.of(2026, 10, 30, 22, 12), set("set the alarm for one minute from now", now)?.at)
        assertEquals(LocalDateTime.of(2026, 10, 30, 22, 12), set("set the alarm to 1 minute from now", now)?.at)
        assertEquals(LocalDateTime.of(2026, 10, 30, 22, 12), set("set an alarm for a minute from now", now)?.at)
        assertEquals(LocalDateTime.of(2026, 10, 30, 22, 26), set("set an alarm for 15 minutes from now", now)?.at)
        assertEquals(LocalDateTime.of(2026, 10, 30, 22, 26), set("set an alarm for in 15 minutes", now)?.at)
        // A bare duration with no "in" or "from now" is still not a time.
        assertNull(AlarmCommand.parse("set an alarm for 15 minutes", now))
        // Not a guess about AM or PM: it is a duration.
        assertEquals(false, set("set an alarm in 8 hours", now)?.guessedHalfOfDay)
        // Too far ahead goes to the assistant.
        assertNull(AlarmCommand.parse("set an alarm in 100 hours", now))
        assertNull(AlarmCommand.parse("set an alarm in 10 seconds", now))
    }

    @Test
    fun aLabelIsKeptInTheUsersWords() {
        assertEquals("Gym", set("set an alarm for 6 am called Gym", at(1))?.label)
        assertEquals("take pills", set("set an alarm for 8 pm with the label take pills", at(1))?.label)
        assertNull(set("set an alarm for 6 am", at(1))?.label)
    }

    @Test
    fun cancelAndQuery() {
        fun cancel(t: String) = AlarmCommand.parse(t, at(1)) as? AlarmCommand.Cancel
        assertEquals(AlarmCommand.Cancel(null, false, false), cancel("turn off my alarm"))
        assertEquals(AlarmCommand.Cancel(null, false, false), cancel("cancel the alarm"))
        assertEquals(AlarmCommand.Cancel(null, false, true), cancel("cancel all alarms"))
        assertEquals(AlarmCommand.Cancel(null, false, true), cancel("delete all my alarms"))
        assertEquals(AlarmCommand.Cancel(LocalTime.of(6, 0), true, false), cancel("cancel my 6 AM alarm"))
        assertEquals(AlarmCommand.Cancel(LocalTime.of(18, 30), true, false), cancel("cancel the alarm for 6:30 pm"))
        assertEquals(AlarmCommand.Cancel(LocalTime.of(6, 0), false, false), cancel("turn off my 6 o'clock alarm"))
        assertEquals(AlarmCommand.Cancel(LocalTime.of(6, 0), false, false), cancel("turn off the 6 alarm"))
        // The 2026-11-03 14:25 directives, and the spoken forms around them.
        // v58: the day is kept, since Wakelark's own alarms at the same time on two days are two alarms.
        val tomorrow = at(1).toLocalDate().plusDays(1)
        val seven = AlarmCommand.Cancel(LocalTime.of(7, 0), true, false, tomorrow)
        for (t in listOf("delete the 7 am alarm for tomorrow", "delete the alarm for tomorrow at 7 am", "delete the alarm for tomorrow at 7:00 a.m.",
            "delete tomorrow's 7 am alarm", "cancel the 7 am alarm tomorrow", "turn off my 7 am alarm for tomorrow morning")) assertEquals(t, seven, cancel(t))
        assertEquals(AlarmCommand.Cancel(LocalTime.of(7, 0), true, false, at(1).toLocalDate()), cancel("remove the 7 am alarm on friday"))
        assertEquals(AlarmCommand.Cancel(LocalTime.of(14, 0), true, false, tomorrow), cancel("delete the 2 PM alarm for tomorrow"))
        assertEquals(AlarmCommand.Cancel(LocalTime.of(14, 0), true, false), cancel("delete the 2 PM alarm"))
        assertEquals(AlarmCommand.Cancel(null, false, true, tomorrow), cancel("delete all my alarms for tomorrow"))
        assertEquals(AlarmCommand.Cancel(null, false, true), cancel("delete all alarms"))
        assertNull(AlarmCommand.parse("set an alarm for tomorrow at 7 am", at(1)) as? AlarmCommand.Cancel)
        for (q in listOf("what alarms do I have", "do I have an alarm set", "when is my next alarm", "what's my next alarm", "what time is my alarm", "any alarms", "list my alarms", "list all my alarms", "read my alarms")) {
            assertEquals(q, AlarmCommand.Query, AlarmCommand.parse(q, at(1)))
        }
    }

    @Test
    fun showMyAlarmsOpensTheScreenNotTheReadOut() {
        // "show" is the screen (AlarmsScreenCommand); "list" is the spoken list.
        assertNull(AlarmCommand.parse("show my alarms", at(1)))
        assertEquals(AlarmCommand.Query, AlarmCommand.parse("list my alarms", at(1)))
    }

    @Test
    fun dayWordsResolveToDates() {
        val now = at(10)   // Friday 2026-10-30
        val table = listOf(
            "delete the alarm for tomorrow" to now.toLocalDate().plusDays(1),
            "delete the alarm today" to now.toLocalDate(),
            "turn off tonight's alarm" to now.toLocalDate(),
            "delete my monday alarm" to now.toLocalDate().plusDays(3),
            "delete the friday alarm" to now.toLocalDate(),
            "delete the alarm" to null,
        )
        for ((t, d) in table) assertEquals(t, d, (AlarmCommand.parse(t, now) as? AlarmCommand.Cancel)?.day)
    }

    @Test
    fun nearMissesAreNotAlarms() {
        val notAlarms = listOf(
            "what is a good alarm app", "my alarm didn't go off", "the alarm is too loud", "alarm clock radio", "how do alarms work",
            "set an alarm", "wake me when we get there", "remind me at 6 to set an alarm", "remind me at 6 to call sam",
            "set a timer for 8 hours", "set a timer for 20 minutes", "remind me in 20 minutes to flip the steaks",
            "stop the alarm", "got it", "I need to wake up early", "what time should I set the alarm for", "set the thermostat for 6",
            "cancel the timer", "cancel the reminder to call sam", "wake up", "what's the alarm code",
        )
        for (t in notAlarms) assertNull(t, AlarmCommand.parse(t, at(21)))
    }

    @Test
    fun spokenTime() {
        val now = at(21)
        assertEquals("6 AM tomorrow", AlarmTime.spoken(at(6).plusDays(1), now))
        assertEquals("11:30 PM", AlarmTime.spoken(at(23, 30), now))
        assertEquals("noon on Monday", AlarmTime.spoken(at(12).plusDays(3), now))
    }

    @Test
    fun deleteWordsReplyDeletedAndTurnOffKeepsItsWord() {
        val now = LocalDateTime.of(2026, 11, 28, 23, 0)
        fun cancel(t: String) = AlarmCommand.parse(t, now) as AlarmCommand.Cancel
        for (t in listOf("delete the 1 am alarm", "remove my alarm", "clear all alarms", "get rid of the 1 am alarm")) assertTrue(t, cancel(t).deleted)
        for (t in listOf("turn off the 1 am alarm", "cancel the alarm", "disable my alarm")) assertFalse(t, cancel(t).deleted)
    }
}

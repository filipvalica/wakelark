package app.wakelark.timers

import app.wakelark.timers.ReminderCommand.Cancel
import app.wakelark.timers.ReminderCommand.Past
import app.wakelark.timers.ReminderCommand.Query
import app.wakelark.timers.ReminderCommand.Set
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReminderCommandTest {
    /** Thursday 2026-10-29, 14:00. */
    private val now = LocalDateTime.of(2026, 10, 29, 14, 0)
    private fun p(s: String, at: LocalDateTime = now) = ReminderCommand.parse(s, at)
    private fun d(day: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 10, day, h, m)

    @Test
    fun clockTimes() {
        assertEquals(Set(d(29, 17), "call sam"), p("remind me at 5 pm to call sam"))
        assertEquals(Set(d(29, 17), "call Sam"), p("Remind me at 5 PM to call Sam."))
        assertEquals(Set(d(29, 17), "call sam"), p("hey isaac, remind me at five p.m. to call sam"))
        assertEquals(Set(d(29, 17, 30), "call sam"), p("remind me at 5:30 pm to call sam"))
        assertEquals(Set(d(29, 17, 30), "call sam"), p("remind me at five thirty pm to call sam"))
        assertEquals(Set(d(29, 17, 5), "call sam"), p("remind me at five oh five p m to call sam"))
        assertEquals(Set(d(29, 17, 45), "call sam"), p("remind me at quarter to six to call sam"))
        assertEquals(Set(d(29, 17, 30), "call sam"), p("remind me at half past five to call sam"))
        assertEquals(Set(d(29, 18, 44), "call sam"), p("remind me at 18:44 to call sam"))
        assertEquals(Set(d(29, 18), "call sam"), p("remind me at 18 to call sam"))
        assertEquals(Set(d(30, 12), "eat"), p("remind me at noon to eat"))
        assertEquals(Set(d(29, 12), "eat"), p("remind me at noon to eat", d(29, 9)))
        assertEquals(Set(d(30, 0), "sleep"), p("remind me at midnight to sleep"))
    }

    @Test
    fun hourWithoutAmPmTakesTheNextOne() {
        assertEquals(Set(d(29, 17), "call sam"), p("remind me at 5 to call sam"))          // 14:00 -> 5 pm
        assertEquals(Set(d(30, 7), "call sam"), p("remind me at 7 to call sam", d(29, 20))) // 8 pm -> 7 am
        assertEquals(Set(d(29, 15), "x"), p("remind me at 3 to x", d(29, 13, 59)))
        assertEquals(Set(d(29, 9), "x"), p("remind me at 9 to x", d(29, 7)))
    }

    @Test
    fun timeWithAnyOrder() {
        assertEquals(Set(d(29, 17), "call sam"), p("remind me to call sam at 5 pm"))
        assertEquals(Set(d(30, 9), "call sam"), p("remind me to call sam tomorrow at 9"))
        assertEquals(Set(d(30, 9), "call sam"), p("remind me to call sam at 9 tomorrow"))
        assertEquals(Set(d(29, 20), "call sam"), p("remind me to call sam tonight"))
        assertEquals(Set(d(29, 17), "call my mom"), p("remind me to call my mom at 5 pm"))
        assertEquals(Set(d(29, 17), "call sam"), p("set a reminder for 5 pm to call sam"))
        assertEquals(Set(d(29, 17), "call sam"), p("set a reminder to call sam at 5 pm"))
        assertEquals(Set(d(30, 9), "call sam"), p("set a reminder for tomorrow to call sam"))
        assertEquals(Set(d(29, 17), "call sam"), p("could you remind me at 5 pm to call sam please"))
        assertEquals(Set(d(29, 17), "call sam about the quote"), p("remind me at 5 pm to call sam about the quote"))
    }

    @Test
    fun dayWords() {
        assertEquals(Set(d(30, 9), "call sam"), p("remind me tomorrow at 9 to call sam"))
        assertEquals(Set(d(30, 9), "call sam"), p("remind me tomorrow at 9 am to call sam"))
        assertEquals(Set(d(30, 9), "call sam"), p("remind me tomorrow to call sam"))
        assertEquals(Set(d(30, 9), "call sam"), p("remind me tomorrow morning to call sam"))
        assertEquals(Set(d(30, 15), "call sam"), p("remind me tomorrow afternoon to call sam"))
        assertEquals(Set(d(30, 18), "call sam"), p("remind me tomorrow evening to call sam"))
        assertEquals(Set(d(30, 20), "call sam"), p("remind me tomorrow night to call sam"))
        assertEquals(Set(d(30, 15), "call sam"), p("remind me tomorrow at 3 to call sam"))   // 1 to 6 is afternoon
        assertEquals(Set(d(30, 11), "call sam"), p("remind me tomorrow at 11 to call sam"))
        assertEquals(Set(d(30, 8), "call sam"), p("remind me tomorrow morning at 8 to call sam"))
        assertEquals(Set(d(29, 20), "call sam"), p("remind me tonight to call sam"))
        assertEquals(Set(d(29, 21), "call sam"), p("remind me tonight at 9 to call sam"))
        assertEquals(Set(d(29, 18), "call sam"), p("remind me this evening to call sam"))
        assertEquals(Set(d(29, 15), "call sam"), p("remind me this afternoon to call sam", d(29, 11)))
        assertEquals(Set(d(29, 9), "call sam"), p("remind me this morning to call sam", d(29, 7)))
        assertEquals(Set(d(30, 9), "call sam"), p("remind me on friday to call sam"))
        assertEquals(Set(d(30, 14), "call sam"), p("remind me on friday at 2 pm to call sam"))
        assertEquals(Set(LocalDateTime.of(2026, 11, 3, 9, 0), "call sam"), p("remind me next tuesday to call sam"))
        assertEquals(Set(d(30, 17), "call sam"), p("remind me tomorrow at 5 pm to call sam"))
    }

    @Test
    fun daysAndLongHoursAhead() {
        val at = LocalDateTime.of(2026, 10, 29, 14, 3, 41, 500)
        assertEquals(Set(LocalDateTime.of(2026, 11, 1, 14, 3), "renew the permit"), p("remind me in 3 days to renew the permit", at))
        assertEquals(Set(LocalDateTime.of(2026, 11, 1, 14, 3), "renew the permit"), p("remind me in three days to renew the permit", at))
        assertEquals(Set(LocalDateTime.of(2026, 11, 1, 14, 3), "renew the permit"), p("remind me to renew the permit in 3 days", at))
        assertEquals(Set(LocalDateTime.of(2026, 10, 30, 14, 3), "x"), p("remind me in 1 day to x", at))
        assertEquals(Set(LocalDateTime.of(2026, 11, 1, 9, 0), "call sam"), p("remind me in 3 days in the morning to call sam", at))
        assertEquals(Set(LocalDateTime.of(2026, 11, 1, 18, 0), "call sam"), p("remind me to call sam in 3 days in the evening", at))
        assertEquals(Set(LocalDateTime.of(2026, 10, 30, 20, 3), "x"), p("remind me in 30 hours to x", at))
        assertEquals(Set(LocalDateTime.of(2026, 10, 30, 20, 3), "x"), p("remind me to x in 30 hours", at))
        assertEquals(Set(LocalDateTime.of(2026, 11, 6, 14, 3), "x"), p("remind me in 8 days to x", at))
        assertNull(p("remind me in 9 days to x", at))        // beyond MAX_DAYS: the assistant
        assertNull(p("remind me in 0 days to x", at))
        assertNull(p("remind me in 24 hours to x", at))      // up to 24 h stays a timer
        assertNull(p("remind me in 5 hours to x", at))
        assertNull(p("remind me in 20 minutes to x", at))
        assertNull(p("remind me in 3 days", at))             // no thing to remind about
        assertEquals("next Thursday at 2 PM", ReminderCommand.spokenWhen(LocalDateTime.of(2026, 11, 5, 14, 0), now))
        assertEquals("on Sunday at 2 PM", ReminderCommand.spokenWhen(LocalDateTime.of(2026, 11, 1, 14, 0), now))
    }

    @Test
    fun constants() {
        assertEquals(9, ReminderCommand.MORNING.hour)
        assertEquals(15, ReminderCommand.AFTERNOON.hour)
        assertEquals(18, ReminderCommand.EVENING.hour)
        assertEquals(20, ReminderCommand.TONIGHT.hour)
    }

    @Test
    fun timeOnlyRollsToTomorrowWhenPassed() {
        assertEquals(Set(d(30, 13), "x"), p("remind me at 1 pm to x"))
        assertEquals(Past("x"), p("remind me today at 1 pm to x"))
        assertEquals(Past("x"), p("remind me this morning to x"))
    }

    @Test
    fun queryAndCancel() {
        assertEquals(Query, p("what reminders do I have"))
        assertEquals(Query, p("What reminders do I have?"))
        assertEquals(Query, p("list my reminders"))
        assertEquals(Query, p("any reminders"))
        assertEquals(Query, p("do I have any reminders"))
        assertEquals(Query, p("what are my reminders"))
        assertEquals(Cancel("call sam", false), p("cancel the reminder to call sam"))
        assertEquals(Cancel("call sam", false), p("cancel the call sam reminder"))
        assertEquals(Cancel("dentist", false), p("delete the reminder about the dentist"))
        assertEquals(Cancel(null, true), p("cancel all reminders"))
        assertEquals(Cancel(null, true), p("cancel my reminders"))
        assertEquals(Cancel(null, false), p("cancel the reminder"))
    }

    @Test
    fun everythingElseIsForOthers() {
        assertNull(p("remind me in 20 minutes to flip the steaks"))   // TimerCommand
        assertNull(p("remind me in nine days to call the plumber"))   // beyond MAX_DAYS
        assertNull(p("remind me to call sam"))                         // no time: the assistant asks
        assertNull(p("remind me to call sam in the morning"))
        assertNull(p("remind me today to call sam"))
        assertNull(p("remind me at 5 pm"))                             // nothing to do
        assertNull(p("remind me next month to pay rent"))
        assertNull(p("remind me at 25 to call sam"))
        assertNull(p("what time is it"))
        assertNull(p("cancel the timer"))
        assertNull(p("set a timer for 5 minutes"))
        assertNull(p("remind me at 5 pm on the 3rd to call sam"))
    }

    @Test
    fun spokenForms() {
        assertEquals("5 PM", ReminderCommand.clock(java.time.LocalTime.of(17, 0)))
        assertEquals("5:30 PM", ReminderCommand.clock(java.time.LocalTime.of(17, 30)))
        assertEquals("9 AM", ReminderCommand.clock(java.time.LocalTime.of(9, 0)))
        assertEquals("noon", ReminderCommand.clock(java.time.LocalTime.NOON))
        assertEquals("12:05 AM", ReminderCommand.clock(java.time.LocalTime.of(0, 5)))
        assertEquals("at 5 PM", ReminderCommand.spokenWhen(d(29, 17), now))
        assertEquals("tomorrow at 9 AM", ReminderCommand.spokenWhen(d(30, 9), now))
        assertEquals("on Saturday at 9 AM", ReminderCommand.spokenWhen(d(31, 9), now))
    }
}

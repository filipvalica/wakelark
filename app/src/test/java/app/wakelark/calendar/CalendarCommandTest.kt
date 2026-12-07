package app.wakelark.calendar

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CalendarCommandTest {
    @Test
    fun asksAboutTheCalendarAreCaught() {
        for ((say, want) in listOf(
            "What's on my calendar today?" to CalendarCommand.TODAY,
            "what's on my calendar" to CalendarCommand.TODAY,
            "what's my schedule tomorrow" to CalendarCommand.TOMORROW,
            "hey isaac what is on the calendar tomorrow please" to CalendarCommand.TOMORROW,
            "do I have any meetings today" to CalendarCommand.TODAY,
            "read me my calendar" to CalendarCommand.TODAY,
            "what's my next meeting" to CalendarCommand.NEXT,
            "when is my next appointment" to CalendarCommand.NEXT,
        )) assertEquals(say, want, CalendarCommand.parse(say))
    }

    @Test
    fun otherQuestionsGoToTheAssistant() {
        for (say in listOf("what's tomorrow", "what's the weather today", "add a meeting to my calendar tomorrow", "what's on my task list today", "what do I have to do today", "put lunch on my calendar"))
            assertNull(say, CalendarCommand.parse(say))
    }

    private val zone = ZoneId.of("America/Chicago")
    private val today = LocalDate.of(2026, 11, 18)
    private fun at(h: Int, m: Int = 0) = today.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun replySaysCountTimesAndAllDay() {
        val ev = listOf(
            CalendarEvent("Birthday", today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), true),
            CalendarEvent("Standup", at(9), false), CalendarEvent("Lunch", at(12, 30), false),
        )
        assertEquals("3 events today: Birthday, all day, Standup at 9 am, and Lunch at 12:30 pm.", CalendarReply.line(CalendarCommand.TODAY, ev, zone, today))
    }

    @Test
    fun replyEmptyOneAndMore() {
        assertEquals("Nothing on your calendar tomorrow.", CalendarReply.line(CalendarCommand.TOMORROW, emptyList(), zone, today))
        assertEquals("One event today: Dentist at 4 pm.", CalendarReply.line(CalendarCommand.TODAY, listOf(CalendarEvent("Dentist", at(16), false)), zone, today))
        val many = (8..14).map { CalendarEvent("E$it", at(it), false) }
        assertEquals(true, CalendarReply.line(CalendarCommand.TODAY, many, zone, today).endsWith("And 2 more."))
    }

    @Test
    fun nextNamesTheDayWhenNotToday() {
        val tmr = today.plusDays(1).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals("Your next event is Review, tomorrow at 10 am.", CalendarReply.line(CalendarCommand.NEXT, listOf(CalendarEvent("Review", tmr, false)), zone, today))
        assertEquals("Nothing else on your calendar for the next week.", CalendarReply.line(CalendarCommand.NEXT, emptyList(), zone, today))
    }

    @Test fun excludeMatchesNotesIgnoringCase() {
        val ev = listOf(
            CalendarEvent("Pay rent", 0, true, "Reminder t12 from the Task list"),
            CalendarEvent("Birthday", 0, true, "Cake"),
            CalendarEvent("Standup", 0, false, ""),
        )
        val r = CalendarFilter.apply(ev, "task LIST")
        assertEquals(listOf("Birthday", "Standup"), r.events.map { it.title })
        assertEquals(1, r.leftOut)
        assertEquals(0, CalendarFilter.apply(ev, "").leftOut)
        assertEquals(0, CalendarFilter.apply(ev, "   ").leftOut)
        assertEquals(false, CalendarFilter.excludes(null, "x"))
    }

    @Test fun replyEndsWithTheLeftOutCount() {
        val zone = ZoneOffset.UTC
        val today = LocalDate.of(2026, 11, 20)
        val one = listOf(CalendarEvent("Dentist", today.atTime(16, 0).toInstant(zone).toEpochMilli(), false))
        assertEquals("One event today: Dentist at 4 pm, plus 3 reminders.", CalendarReply.line(CalendarCommand.TODAY, one, zone, today, 3))
        assertEquals("One event today: Dentist at 4 pm, plus 1 reminder.", CalendarReply.line(CalendarCommand.TODAY, one, zone, today, 1))
        assertEquals("Nothing on your calendar today, plus 2 reminders.", CalendarReply.line(CalendarCommand.TODAY, emptyList(), zone, today, 2))
        assertEquals("One event today: Dentist at 4 pm.", CalendarReply.line(CalendarCommand.TODAY, one, zone, today))
    }

    @Test fun nextCountsOnlyTheLeftOutEventsUpToTheOneRead() {
        val kept = listOf(CalendarEvent("Review", 5_000, false))
        assertEquals(2, CalendarFilter.leftOutCount(true, kept, listOf(1_000, 5_000, 9_000)))
        assertEquals(3, CalendarFilter.leftOutCount(true, emptyList(), listOf(1_000, 5_000, 9_000)))
        assertEquals(3, CalendarFilter.leftOutCount(false, kept, listOf(1_000, 5_000, 9_000)))
    }
}

package app.wakelark.calendar

import app.wakelark.util.SpokenText
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Spoken calendar questions, answered on the phone from its own calendar: "what's on my calendar
 * today", "what's my schedule tomorrow", "do I have any meetings today", "what's my next meeting".
 * Every phrase names the calendar, the schedule, meetings, appointments or events, so a question
 * about tasks or the weather still goes to the assistant. Read-only; [CalendarReader] is the
 * Android side and [CalendarReply] the words.
 */
enum class CalendarCommand {
    TODAY, TOMORROW, NEXT;

    companion object {
        private const val THING = "(?:the |my |any |an? )?(?:calendar|schedule|agenda|meetings?|appointments?|events?)"
        private const val DAY = "(today|tomorrow|tonight)"
        private val LEAD = Regex("^(?:(?:hey )?isaac )?(?:can you |could you |please )*")
        private val TRAILING = Regex("(?: (?:please|now|thanks|thank you|isaac))+$")
        private val NEXT_RE = Regex("^(?:what(?:'s| is) |when(?:'s| is) |tell me |read me )?(?:my |the )?next (?:calendar )?(?:meeting|appointment|event)(?: (?:is|today))?$")
        private val DAY_RE = Regex(
            "^(?:what(?:'s| is| do i have| have i got)? (?:on )?(?:my |the )?(?:calendar|schedule|agenda)(?: for)? ?$DAY?|" +
                "(?:what(?:'s| is) )?(?:on )?$THING $DAY|" +
                "(?:do|have) i (?:have|got) (?:any |an? )?(?:meetings?|appointments?|events?)(?: on my calendar)? ?$DAY?|" +
                "(?:read|check|show|tell) (?:me )?(?:my |the )?(?:calendar|schedule|agenda)(?: for)? ?$DAY?|" +
                "what(?:'s| is) $DAY (?:on )?(?:my |the )?(?:calendar|schedule|agenda))$",
        )

        fun parse(utterance: String): CalendarCommand? {
            val s = SpokenText.norm(utterance).replace(LEAD, "").replace(TRAILING, "").trim()
            if (s.isEmpty() || s.split(' ').size > 9) return null
            if (NEXT_RE.matches(s)) return NEXT
            val m = DAY_RE.matchEntire(s) ?: return null
            val day = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
            return if (day == "tomorrow") TOMORROW else TODAY
        }
    }
}

/** One calendar instance, the fields the answer needs. [startMs] is UTC midnight for an all-day event. */
data class CalendarEvent(val title: String, val startMs: Long, val allDay: Boolean, val notes: String = "")

/** The events to read, and how many the "leave out events whose notes contain" setting kept out. */
data class CalendarRead(val events: List<CalendarEvent>, val leftOut: Int = 0)

object CalendarFilter {
    /** True when [notes] contains [exclude], ignoring case; an empty [exclude] matches nothing. */
    fun excludes(notes: String?, exclude: String): Boolean = exclude.isNotBlank() && notes.orEmpty().contains(exclude.trim(), ignoreCase = true)

    /**
     * How many left-out events to mention. "Next" speaks one event, so only the left-out ones that start no later than it
     * count (all of them when nothing is left to read); a day answer counts every one of the day.
     */
    fun leftOutCount(next: Boolean, kept: List<CalendarEvent>, excludedStarts: List<Long>): Int =
        if (!next || kept.isEmpty()) excludedStarts.size else excludedStarts.count { it <= kept.first().startMs }

    fun apply(events: List<CalendarEvent>, exclude: String): CalendarRead =
        events.partition { !excludes(it.notes, exclude) }.let { (kept, out) -> CalendarRead(kept, out.size) }
}

/** What the phone says: one place, so every ending has a line and a test. */
object CalendarReply {
    const val NO_PERMISSION = "I need calendar access first."
    const val ERROR = "I couldn't read the calendar."
    private const val MAX_SPOKEN = 5
    private val CLOCK = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    /** [events] in start order, already limited to the asked day (or the future, for NEXT). */
    fun line(cmd: CalendarCommand, events: List<CalendarEvent>, zone: ZoneId, today: LocalDate, leftOut: Int = 0): String {
        val line = base(cmd, events, zone, today)
        return if (leftOut > 0) line.removeSuffix(".") + ", plus $leftOut " + (if (leftOut == 1) "reminder" else "reminders") + "." else line
    }

    private fun base(cmd: CalendarCommand, events: List<CalendarEvent>, zone: ZoneId, today: LocalDate): String {
        val day = if (cmd == CalendarCommand.TOMORROW) "tomorrow" else "today"
        if (events.isEmpty()) return if (cmd == CalendarCommand.NEXT) "Nothing else on your calendar for the next week." else "Nothing on your calendar $day."
        if (cmd == CalendarCommand.NEXT) return "Your next event is ${one(events.first(), zone, today, withDay = true)}."
        val shown = events.take(MAX_SPOKEN).map { one(it, zone, today, withDay = false) }
        val more = events.size - shown.size
        val count = if (events.size == 1) "One event $day" else "${events.size} events $day"
        val list = when (shown.size) {
            1 -> shown[0]
            2 -> "${shown[0]} and ${shown[1]}"
            else -> shown.dropLast(1).joinToString(", ") + ", and " + shown.last()
        }
        return "$count: $list." + if (more > 0) " And $more more." else ""
    }

    private fun one(e: CalendarEvent, zone: ZoneId, today: LocalDate, withDay: Boolean): String {
        val title = e.title.ifBlank { "an event" }
        if (e.allDay) {
            val d = Instant.ofEpochMilli(e.startMs).atZone(ZoneOffset.UTC).toLocalDate()
            return if (withDay && d != today) "$title, ${dayWord(d, today)}, all day" else "$title, all day"
        }
        val at = Instant.ofEpochMilli(e.startMs).atZone(zone)
        val clock = at.toLocalTime().let { if (it == LocalTime.NOON) "noon" else CLOCK.format(at).lowercase(Locale.US).replace(":00", "") }
        return if (withDay && at.toLocalDate() != today) "$title, ${dayWord(at.toLocalDate(), today)} at $clock" else "$title at $clock"
    }

    private fun dayWord(d: LocalDate, today: LocalDate): String =
        if (d == today.plusDays(1)) "tomorrow" else d.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.US)
}

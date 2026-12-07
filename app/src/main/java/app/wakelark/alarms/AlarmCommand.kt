package app.wakelark.alarms

import app.wakelark.timers.ReminderCommand
import app.wakelark.timers.TimerCommand
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/**
 * Spoken alarms, matched on the phone: "wake me up at 6", "set an alarm for 6:30 am", "alarm for 7
 * tomorrow", "set an alarm in 8 hours", "cancel my 6 AM alarm", "what alarms do I have".
 *
 * An alarm word is required ("alarm", "wake me"), so "remind me at 6 to ..." stays a reminder and
 * "set a timer for 8 hours" stays a timer. Whole sentence only: "what is a good alarm app" and
 * "my alarm did not go off" are for the assistant.
 *
 * The hour rule is pure and tested ([AlarmTime]): a bare hour ("6") takes the next time that hour
 * comes round, so at 9 pm it is 6 AM tomorrow and at 5 am it is 6 AM today. A bare hour on a
 * later day ("tomorrow at 7") reads as morning, since that is what an alarm is. "Wake me up at 6" is
 * always the next AM occurrence of that hour (at 3 pm: 6 AM tomorrow, not 6 PM today). The report always
 * says AM or PM so a wrong guess is heard at once.
 *
 * Pure Kotlin with an injected clock; [AlarmRunner] does the Android side.
 */
sealed class AlarmCommand {
    /** [at]: when it rings. [label]: the message, when one was said. [guessedHalfOfDay]: the AM or PM was not said. */
    data class Set(val at: LocalDateTime, val label: String?, val guessedHalfOfDay: Boolean) : AlarmCommand()
    /** The words were an alarm but the time they name is already gone today. */
    object Past : AlarmCommand() { override fun toString() = "Past" }
    /** The time named passed 0 to 2 minutes ago, most likely while the words were on their way: offered for tomorrow, not set for it. */
    data class JustPassed(val time: LocalTime) : AlarmCommand()
    /**
     * [time]: "cancel my 6 AM alarm" (hour 1..12 with [hasHalf] false means either half); null for "the alarm" / [all].
     * [day]: the day named ("the 2 PM alarm for tomorrow"), null when none was said.
     */
    data class Cancel(val time: LocalTime?, val hasHalf: Boolean, val all: Boolean, val day: LocalDate? = null) : AlarmCommand() {
        /** Wording only ("Deleted" or "Turned off"), so it is left out of equality: the same alarm goes either way. */
        var deleted = false
            private set
        internal fun saying(deleted: Boolean) = apply { this.deleted = deleted }
    }
    object Query : AlarmCommand() { override fun toString() = "Query" }

    companion object {
        /** Furthest ahead an alarm may be set by voice. */
        const val MAX_HOURS = 72L

        /** Directive phrase the assistant is asked to send. */
        const val DIRECTIVE_EXAMPLE = "set an alarm for 6 am"

        private const val NOUN = "(?:alarm clock|alarm|wake up call)"
        private val SET_VERB = "(?:set|create|make|put|add|schedule|start)(?: me| us)?(?: up)?"
        private val SET_A = Regex("^$SET_VERB (?:an |a |another |a new |the |my )?$NOUN(?: (.*))?$")
        private val NEED_A = Regex("^(?:i need|i want|i would like|i'd like|i'll need)(?: to have)?(?: an| a) $NOUN(?: (.*))?$")
        private val BARE_A = Regex("^(?:an |a )?$NOUN (.+)$")
        private val WAKE = Regex("^wake me(?: up)?(?: (.*))?$")
        private val LABEL = Regex(" (?:called|named|labeled|labelled|saying|with (?:the )?(?:label|name|message|title)) (.+)$")

        private const val CLOCK = "\\d{1,2}(?::\\d{2})?(?: ?[ap]m)?"
        private val CANCEL = Regex(
            "^(?:cancel|delete|remove|clear|turn off|switch off|disable|kill|get rid of)(?: (all|every))?(?: of)?(?: the| my)?(?: next)?(?: ($CLOCK))?" +
                " ${NOUN.replace("wake up call", "wake up call|alarms|alarm clocks")}(?: (?:for|at) ($CLOCK))?$",
        )
        private val DELETE_VERB = Regex("^(?:delete|remove|clear|get rid of)\\b")
        private val CANCEL_ALL = Regex("^(?:cancel|delete|remove|clear|turn off|switch off|disable|get rid of) (?:all|every|each)(?: of)?(?: the| my)? alarms?(?: clocks?)?$|^(?:cancel|delete|remove|clear) (?:the |my )?alarms$")
        private val DAY_FILLER = Regex(" (?:(?:for|on) )?(?:tomorrow|today|tonight|this morning|monday|tuesday|wednesday|thursday|friday|saturday|sunday)(?:'s)?(?: morning)?(?= |$)")
        private val QUERY = Regex(
            "^(?:(?:what|which)(?: are)?(?: the| my| all)? alarms?(?: do (?:i|you) have| are there| have i got| are set| are coming up| is set)?(?: set| left| today| tomorrow| coming up)?" +
                "|(?:what|when)(?:'s| is| are) (?:the |my )?next alarm(?: set for)?" +
                "|what time is (?:the |my )(?:next )?alarm(?: set for)?|what time is my alarm set for" +
                "|(?:list|check|read)(?: me)?(?: the| my| all)?(?: of)?(?: my| the)? alarms?" +
                "|(?:do i have|are there|have i got|is there) (?:an?|any) alarms?(?: set| left| today| tomorrow)?" +
                "|any alarms?(?: set| left| today| tomorrow)?" +
                "|how many alarms?(?: do i have| are there| are set)?)$",
        )
        private val DAYS = mapOf(
            "monday" to DayOfWeek.MONDAY, "tuesday" to DayOfWeek.TUESDAY, "wednesday" to DayOfWeek.WEDNESDAY,
            "thursday" to DayOfWeek.THURSDAY, "friday" to DayOfWeek.FRIDAY, "saturday" to DayOfWeek.SATURDAY, "sunday" to DayOfWeek.SUNDAY,
        )

        /** The command [utterance] is, or null when it is anything else. */
        fun parse(utterance: String, now: LocalDateTime = LocalDateTime.now()): AlarmCommand? {
            val s = ReminderCommand.norm(utterance.replace("%", " percent").replace(Regex("(?i)\\bfrom now\\b"), "fromnow")).replace(Regex(" o'?clock\\b"), "").trim()
            if (s.isEmpty() || s.split(' ').size > 22 || !s.contains("alarm") && !s.startsWith("wake me") && !s.contains("wake up call")) return null
            if (QUERY.matches(s)) return Query
            // "Delete the 7 am alarm for tomorrow" / "delete the alarm for tomorrow at 7 am" (2026-11-03 14:25, both
            // forms went unanswered): day words are removed before the CANCEL patterns match; the day is read
            // separately by dayNamed and used to pick among own alarms.
            val sc = (" $s").replace(DAY_FILLER, " ").replace(Regex("\\s+"), " ").trim()
            // Own alarms are matched by day as well: two alarms at 2 PM, today and tomorrow, are different alarms.
            val day = dayNamed(s, now)
            // The alarm is removed either way; the reply says the word the user used ("Deleted", not "Turned off").
            val deleted = DELETE_VERB.containsMatchIn(sc)
            if (CANCEL_ALL.matches(sc)) return Cancel(null, false, all = true, day = day).saying(deleted)
            CANCEL.matchEntire(sc)?.let { m -> return cancel(m.groupValues[1].isNotEmpty(), m.groupValues[2].ifEmpty { m.groupValues[3] }, day)?.saying(deleted) }
            var rest: String? = null
            val wake = WAKE.matches(s)
            SET_A.matchEntire(s)?.let { rest = it.groupValues[1] }
                ?: NEED_A.matchEntire(s)?.let { rest = it.groupValues[1] }
                ?: BARE_A.matchEntire(s)?.let { rest = it.groupValues[1] }
                ?: WAKE.matchEntire(s)?.let { rest = it.groupValues[1] }
                ?: return null
            var when_ = rest!!.trim()
            var label: String? = null
            LABEL.find(" $when_")?.let { m ->
                label = m.groupValues[1].trim().ifEmpty { null }
                when_ = " $when_".removeRange(m.range).trim()
            }
            when_ = when_.replace(Regex("(?: (?:please|now|thanks|thank you|isaac))+$"), "").trim()
            if (when_.isEmpty()) return null
            val r = AlarmTime.resolve(when_, now, preferMorning = wake) ?: return null
            if (r.past) return Past
            if (r.justPassed) return JustPassed(r.at.toLocalTime())
            if (r.at.isAfter(now.plusHours(MAX_HOURS))) return null
            return Set(r.at, label?.let { originalCase(it, utterance) }, r.guessed)
        }

        private fun originalCase(label: String, original: String): String {
            val re = Regex(label.split(' ').joinToString("[^A-Za-z0-9']+") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
            return re.find(original)?.value ?: label
        }

        /** The day a cancel names: today, tonight, this morning, tomorrow or a weekday (today when it is today); null when none. */
        internal fun dayNamed(s: String, now: LocalDateTime): LocalDate? {
            val words = s.split(' ').map { it.removeSuffix("'s") }
            val today = now.toLocalDate()
            return when {
                words.contains("tomorrow") -> today.plusDays(1)
                words.contains("today") || words.contains("tonight") || (words.contains("this") && words.contains("morning")) -> today
                else -> words.firstNotNullOfOrNull { DAYS[it] }?.let { d -> today.plusDays((((d.value - now.dayOfWeek.value) + 7) % 7).toLong()) }
            }
        }

        private fun cancel(all: Boolean, clock: String, day: LocalDate? = null): Cancel? {
            if (clock.isEmpty()) return Cancel(null, false, all, day)
            val m = Regex("(\\d{1,2})(?::(\\d{2}))?(?: ?([ap]m))?").matchEntire(clock) ?: return null
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            val suffix = m.groupValues[3]
            if (min > 59 || h > 23 || (suffix.isNotEmpty() && h !in 1..12)) return null
            if (suffix.isNotEmpty()) return Cancel(LocalTime.of(h % 12 + if (suffix == "pm") 12 else 0, min), true, all, day)
            // 24 h reading ("18:30") or an hour with no half: 0 and 13..23 are exact, 1..12 means either.
            return Cancel(LocalTime.of(h, min), h == 0 || h > 12, all, day)
        }

        /** True when the alarm at [at] is the one a "cancel" naming [time] ([hasHalf] false: either half of the day) means. */
        fun matches(time: LocalTime, hasHalf: Boolean, at: LocalTime): Boolean =
            at.minute == time.minute && (if (hasHalf) at.hour == time.hour else at.hour % 12 == time.hour % 12)

        internal fun dayOf(token: String): DayOfWeek? = DAYS[token]
    }
}

/** The time half of an alarm phrase: one pure function so every hour rule has a table test. */
object AlarmTime {
    class Result(val at: LocalDateTime, val guessed: Boolean, val past: Boolean = false, val justPassed: Boolean = false)

    private val RELATIVE = Regex("^(?:(?:\\d+(?:\\.\\d+)?) (?:and a half )?(?:hours?|hrs?|minutes?|mins?)(?: and a half)?(?: and)? ?)+$")
    private val CLOCK = Regex("(\\d{1,2})(?::(\\d{2}))?(?: ?([ap]m))?")

    /** "in 8 hours", "8 hours from now", "6", "at 6:30 am", "tomorrow at 7", "7 tomorrow", "friday at 6 am", "noon". Null when it is not a time. */
    fun resolve(phrase: String, now: LocalDateTime, preferMorning: Boolean = false): Result? {
        var t = TimerCommand.digits(phrase.trim()).replace(Regex("\\s+"), " ")
        // Relative: converted to a clock time, rounded to the minute. "for 1 minute from now" and "to 1 minute from now"
        // count too (car 2026-11-22, both missed here, so the assistant did the clock math and the alarm landed tomorrow).
        val lead = t.removePrefix("for ").removePrefix("to ")
        val rel = lead.removePrefix("in ").removeSuffix(" fromnow").trim()
        if ((lead.startsWith("in ") || lead.endsWith(" fromnow")) && RELATIVE.matches(rel)) {
            val ms = TimerCommand.durationMs(rel) ?: return null
            if (ms < 60_000L) return null
            val at = now.plus(Duration.ofMillis(ms)).plusSeconds(30).truncatedTo(ChronoUnit.MINUTES)
            return Result(if (at.isAfter(now)) at else now.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1), guessed = false)
        }
        // With no day said, a time 0 to 2 minutes gone is not moved to tomorrow (a lagged "alarm for 4:36" arriving at 4:37).
        fun recent(a: LocalDateTime) = !a.isAfter(now) && !a.isBefore(now.minusMinutes(2))
        var date: LocalDate? = null
        var part: String? = null
        var explicitToday = false
        var marker = false
        val kept = mutableListOf<String>()
        val toks = t.split(' ')
        var i = 0
        while (i < toks.size) {
            val tok = toks[i]
            when {
                tok == "tomorrow" -> date = now.toLocalDate().plusDays(1)
                tok == "today" -> { date = now.toLocalDate(); explicitToday = true }
                tok == "tonight" -> { date = now.toLocalDate(); explicitToday = true; part = "night" }
                AlarmCommand.dayOf(tok) != null -> {
                    val target = AlarmCommand.dayOf(tok)!!
                    val add = ((target.value - now.dayOfWeek.value) + 7) % 7
                    date = now.toLocalDate().plusDays(add.toLong())
                    if (add == 0) explicitToday = false
                }
                (tok == "on" || tok == "next" || tok == "this") && (toks.getOrNull(i + 1)?.let { AlarmCommand.dayOf(it) } != null || toks.getOrNull(i + 1) == "morning") -> {}
                tok == "in" && toks.getOrNull(i + 1) == "the" && toks.getOrNull(i + 2) in setOf("morning", "afternoon", "evening") -> {}
                tok == "the" && toks.getOrNull(i + 1) in setOf("morning", "afternoon", "evening") -> {}
                tok in setOf("morning", "afternoon", "evening", "night") -> part = tok
                tok == "at" || tok == "for" -> marker = true
                else -> kept += tok
            }
            i++
        }
        t = kept.joinToString(" ")
        val weekdayToday = toks.any { AlarmCommand.dayOf(it) == now.dayOfWeek }
        var time: LocalTime
        when {
            t == "noon" -> time = LocalTime.NOON
            t == "midnight" -> { time = LocalTime.MIDNIGHT; if (date == null) date = now.toLocalDate().plusDays(1) }
            else -> {
                val m = CLOCK.matchEntire(t) ?: return null
                var h = m.groupValues[1].toInt()
                val min = m.groupValues[2].ifEmpty { "0" }.toInt()
                val suffix = m.groupValues[3]
                if (min > 59) return null
                val marked = marker || m.groupValues[2].isNotEmpty() || suffix.isNotEmpty() || date != null || part != null
                // A bare number after "alarm" ("alarm 6") is fine; a bare number elsewhere never reaches here.
                if (!marked && !Regex("^\\d{1,2}$").matches(t)) return null
                if (suffix.isNotEmpty()) {
                    if (h !in 1..12) return null
                    h = h % 12 + if (suffix == "pm") 12 else 0
                } else if (h > 23) {
                    return null
                } else if (h in 1..12) {
                    when {
                        part == "morning" -> h = h % 12
                        part == "afternoon" || part == "evening" -> h = h % 12 + 12
                        part == "night" -> h = if (h == 12) 0 else if (h < 6) h else h % 12 + 12
                        date != null && date != now.toLocalDate() -> {} // later day: a bare hour is the morning one (12 stays noon)
                        // "Wake me up at 6": the next AM occurrence of the hour (12 keeps the general rule below).
                        preferMorning && date == null && h != 12 -> {
                            val am = now.toLocalDate().atTime(h, min)
                            if (recent(am)) return Result(am, true, justPassed = true)
                            return Result(if (am.isAfter(now)) am else am.plusDays(1), true)
                        }
                        else -> {
                            val cands = listOf(LocalTime.of(h % 12, min), LocalTime.of(h % 12 + 12, min))
                            val today = date ?: now.toLocalDate()
                            val next = cands.firstOrNull { today.atTime(it).isAfter(now) }
                            if (next == null) {
                                if (date == null) cands.map { today.atTime(it) }.lastOrNull { recent(it) }?.let { return Result(it, true, justPassed = true) }
                                if (date != null && (!weekdayToday || explicitToday)) return Result(today.atTime(cands[0]), true, past = true)
                                // No day given, or a weekday that is today: both readings have gone, so the earlier one tomorrow (a week on for a weekday).
                                val d = today.plusDays(if (date != null) 7 else 1)
                                return Result(d.atTime(cands[0]), true)
                            }
                            return Result(today.atTime(next), true)
                        }
                    }
                }
                time = LocalTime.of(h, min)
            }
        }
        var d: LocalDate = date ?: run {
            val today = now.toLocalDate().atTime(time)
            if (today.isAfter(now)) now.toLocalDate() else now.toLocalDate().plusDays(1)
        }
        if (date != null && part == "night" && time.hour < 6 && d == now.toLocalDate()) d = d.plusDays(1)
        val at = d.atTime(time)
        if (date == null && recent(now.toLocalDate().atTime(time))) return Result(now.toLocalDate().atTime(time), false, justPassed = true)
        if (!at.isAfter(now)) {
            if (weekdayToday && !explicitToday) return Result(at.plusDays(7), false)
            return Result(at, false, past = true)
        }
        return Result(at, false)
    }

    /** "6 AM", "6:30 PM", "noon". */
    fun clock(t: LocalTime): String = ReminderCommand.clock(t)

    /** [spoken] plus " today" when the date is today: the day is always said in a list. */
    fun listed(at: LocalDateTime, now: LocalDateTime): String {
        val s = spoken(at, now)
        return if (at.toLocalDate() == now.toLocalDate()) "$s today" else s
    }

    /** "6 AM", "6 AM tomorrow", "6 AM on Friday". */
    fun spoken(at: LocalDateTime, now: LocalDateTime): String {
        val days = ChronoUnit.DAYS.between(now.toLocalDate(), at.toLocalDate())
        val c = clock(at.toLocalTime())
        return when {
            days <= 0L -> c
            days == 1L -> "$c tomorrow"
            else -> "$c on ${at.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)}"
        }
    }
}

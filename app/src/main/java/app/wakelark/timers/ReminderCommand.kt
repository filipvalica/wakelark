package app.wakelark.timers

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/**
 * Spoken reminders at a clock time, matched on the phone: "remind me at 5 pm to call Sam",
 * "remind me tomorrow at 9 to ...", "remind me tonight to ...", "what reminders do I have",
 * "cancel the reminder to call Sam". A reminder is a [TimerManager] timer with a label and the
 * remind flag, so it rings, survives a reboot and works offline like any timer.
 *
 * "Remind me in 20 minutes to ..." (or in up to 24 hours) is a [TimerCommand] and stays there; this
 * parser leaves every such phrasing alone. Longer delays are ours: "in 3 days to ..." is the same
 * clock time 3 days later, rounded to the minute, or [MORNING], [AFTERNOON] or [EVENING] when the
 * words end "in the morning" and so on; "in 30 hours to ..." is 30 hours from now, rounded to the
 * minute. Whole numbers only, at most [MAX_DAYS] days (192 hours); more goes to the assistant.
 * Pure Kotlin with an injected clock so the table tests are exact.
 *
 * Times without a clock reading use the constants below. "Tomorrow" or a weekday alone means
 * [MORNING]. A bare hour with no am/pm ("at 5") takes the next time that hour comes round;
 * with "tomorrow" or a weekday it reads 7 to 11 as morning, 12 as noon and 1 to 6 as afternoon.
 */
sealed class ReminderCommand {
    /** [at]: local date and time to fire; [label]: the thing to do, in the user's words. */
    data class Set(val at: LocalDateTime, val label: String) : ReminderCommand()
    /** The words were a reminder but the time they name is already gone. */
    data class Past(val label: String) : ReminderCommand()
    data class Cancel(val label: String?, val all: Boolean) : ReminderCommand()
    object Query : ReminderCommand() { override fun toString() = "Query" }

    companion object {
        val MORNING: LocalTime = LocalTime.of(9, 0)
        val AFTERNOON: LocalTime = LocalTime.of(15, 0)
        val EVENING: LocalTime = LocalTime.of(18, 0)
        val TONIGHT: LocalTime = LocalTime.of(20, 0)

        /** Furthest ahead a spoken reminder may be set ("on Friday"). */
        const val MAX_DAYS = 8L

        private val LEAD = Regex("^(?:(?:hey )?isaac )?(?:(?:can|could|would) you |please )*")
        private val TRAILING = Regex("(?: (?:please|now|thanks|thank you|isaac))+$")
        private val SET_PREFIX = Regex("^(?:set|create|add|make|put) (?:me |up )?(?:a |an |another |a new )?reminder(?: for| at| on)?(?= |$)")
        private val QUERY = Regex(
            "^(?:(?:what|which)(?: are)?(?: the| my| all)? reminders?(?: do (?:i|you) have(?: set| coming up)?| are there| have i got| are set| are coming up)?(?: left| set| today| tomorrow| coming up)?" +
                "|(?:list|show|check|read)(?: me)?(?: the| my| all)?(?: of)?(?: my| the)? reminders?" +
                "|(?:do i have|are there|have i got) any reminders?(?: set| left| today| tomorrow)?" +
                "|any reminders?(?: set| left| today| tomorrow)?" +
                "|how many reminders?(?: do i have| are there| are set)?)$",
        )
        private val IN_FIRST = Regex("^in (\\d{1,3}) (days?|hours?)(?: in the (morning|afternoon|evening))? (?:to|that|about) (.+)$")
        private val IN_LAST = Regex("^(?:to|that|about) (.+?) in (\\d{1,3}) (days?|hours?)(?: in the (morning|afternoon|evening))?$")
        private val CANCEL_ALL = Regex("^(?:cancel|delete|remove|clear|forget|turn off) (?:all|every|each)(?: of)?(?: the| my)? reminders?$|^(?:cancel|delete|remove|clear|forget) (?:the |my )?reminders$")
        private val CANCEL_ONE = Regex("^(?:cancel|delete|remove|clear|forget) (?:the |my )?reminder$")
        private val CANCEL_TO = Regex("^(?:cancel|delete|remove|clear|forget) (?:the |my )?reminder (?:to|about|for|that) (.+)$")
        private val CANCEL_NAMED = Regex("^(?:cancel|delete|remove|clear|forget) (?:the |my )?(.+?) reminder$")

        private val WEEKDAYS = mapOf(
            "monday" to DayOfWeek.MONDAY, "tuesday" to DayOfWeek.TUESDAY, "wednesday" to DayOfWeek.WEDNESDAY,
            "thursday" to DayOfWeek.THURSDAY, "friday" to DayOfWeek.FRIDAY, "saturday" to DayOfWeek.SATURDAY,
            "sunday" to DayOfWeek.SUNDAY,
        )

        /** Lower case, spoken numbers to digits, "5:30" and "5.30" kept, "p m" joined. */
        internal fun norm(utterance: String): String {
            var s = utterance.lowercase()
                .replace(Regex("(\\d)\\s*[:.]\\s*(\\d\\d)\\b"), "$1:$2")
                .replace(Regex("[^a-z0-9:' ]"), " ")
                .replace(Regex("\\s+"), " ").trim()
            s = s.replace(Regex("\\b([ap]) m\\b"), "$1m")
                .replace(Regex("\\b(\\d{1,2}) ?([ap])\\.?m\\b"), "$1 $2m")
            s = s.replace(LEAD, "").trim()
            s = TimerCommand.digits(s)
            // "five thirty" -> "5 30", "seven oh five" -> "7 05"
            s = s.replace(Regex("\\b(\\d{1,2}) (?:oh|o) (\\d)\\b"), "$1 0$2")
            s = s.replace(Regex("\\b(\\d{1,2}) (\\d{2})\\b(?! ?(?:minutes?|mins?|hours?|hrs?|seconds?|secs?))"), "$1:$2")
            s = s.replace(Regex("\\bhalf past (\\d{1,2})\\b"), "$1:30")
                .replace(Regex("\\bquarter past (\\d{1,2})\\b"), "$1:15")
                .replace(Regex("\\bquarter (?:to|till|of) (\\d{1,2})\\b")) { m ->
                    val h = m.groupValues[1].toInt()
                    "${if (h == 1) 12 else h - 1}:45"
                }
            return s.replace(TRAILING, "").trim()
        }

        fun parse(utterance: String, now: LocalDateTime = LocalDateTime.now()): ReminderCommand? =
            parseLower(utterance, now)?.let { withOriginalCase(it, utterance) }

        /** The label as the user said it ("call Sam"), when it can be found in the original words. */
        private fun withOriginalCase(cmd: ReminderCommand, original: String): ReminderCommand {
            fun fix(label: String): String {
                val re = Regex(label.split(' ').joinToString("[^A-Za-z0-9']+") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
                return re.find(original)?.value ?: label
            }
            return when (cmd) {
                is Set -> cmd.copy(label = fix(cmd.label))
                is Past -> cmd.copy(label = fix(cmd.label))
                is Cancel -> cmd.copy(label = cmd.label?.let { fix(it) })
                Query -> cmd
            }
        }

        private fun parseLower(utterance: String, now: LocalDateTime): ReminderCommand? {
            var s = norm(utterance)
            if (s.isEmpty() || s.split(' ').size > 30) return null
            s = s.replace(SET_PREFIX, "remind me").trim()
            if (QUERY.matches(s)) return Query
            if (CANCEL_ALL.matches(s)) return Cancel(null, all = true)
            if (CANCEL_ONE.matches(s)) return Cancel(null, all = false)
            CANCEL_TO.matchEntire(s)?.let { return Cancel(clean(it.groupValues[1]), all = false) }
            CANCEL_NAMED.matchEntire(s)?.let { m ->
                val l = clean(m.groupValues[1])
                if (l != null) return Cancel(l, all = false)
            }
            if (!s.startsWith("remind me ")) return null
            val rest = s.removePrefix("remind me ").trim()
            inDelay(rest, now)?.let { return it }
            if (rest.startsWith("in ")) return null // "in 20 minutes", "in 5 hours": TimerCommand
            return if (rest.startsWith("to ") || rest.startsWith("about ") || rest.startsWith("that ")) {
                taskFirst(rest, now)
            } else {
                whenFirst(rest, now)
            }
        }

        /** "in 3 days to renew the permit", "to renew the permit in 3 days in the morning", "in 30 hours to ...". */
        private fun inDelay(rest: String, now: LocalDateTime): ReminderCommand? {
            val m = IN_FIRST.matchEntire(rest)
            val n: Int; val unit: String; val part: String; val label: String
            if (m != null) {
                n = m.groupValues[1].toInt(); unit = m.groupValues[2]; part = m.groupValues[3]; label = m.groupValues[4]
            } else {
                val l = IN_LAST.matchEntire(rest) ?: return null
                label = l.groupValues[1]; n = l.groupValues[2].toInt(); unit = l.groupValues[3]; part = l.groupValues[4]
            }
            val at = if (unit.startsWith("d")) {
                if (n < 1) return null
                val time = when (part) {
                    "morning" -> MORNING
                    "afternoon" -> AFTERNOON
                    "evening" -> EVENING
                    else -> null
                }
                if (time != null) now.toLocalDate().plusDays(n.toLong()).atTime(time)
                else now.plusDays(n.toLong()).truncatedTo(java.time.temporal.ChronoUnit.MINUTES)
            } else {
                if (n <= 24 || part.isNotEmpty()) return null // up to 24 h is a timer; "hours in the morning" is not a time
                now.plusHours(n.toLong()).truncatedTo(java.time.temporal.ChronoUnit.MINUTES)
            }
            return result(at, label.trim(), now)
        }

        private fun clean(raw: String): String? = raw.replace(Regex("^(?:the|my|a|an) "), "").trim().ifBlank { null }

        /** "remind me [at 5 pm] to call sam": the shortest time phrase followed by to / that / about. */
        private fun whenFirst(rest: String, now: LocalDateTime): ReminderCommand? {
            val words = rest.split(' ')
            for (k in 1..minOf(6, words.size - 2)) {
                val next = words[k]
                if (next != "to" && next != "that" && next != "about") continue
                val w = words.subList(0, k).joinToString(" ")
                val label = words.drop(k + 1).joinToString(" ").trim()
                if (label.isEmpty()) continue
                val at = resolve(w, now) ?: continue
                return result(at, label, now)
            }
            return null
        }

        /** "remind me to call sam [tomorrow at 9]": the longest time phrase at the end. */
        private fun taskFirst(rest: String, now: LocalDateTime): ReminderCommand? {
            val words = rest.split(' ')
            for (k in minOf(6, words.size - 2) downTo 1) {
                val w = words.subList(words.size - k, words.size).joinToString(" ")
                val label = words.subList(1, words.size - k).joinToString(" ").trim()
                if (label.isEmpty()) continue
                val at = resolve(w, now) ?: continue
                return result(at, label, now)
            }
            return null
        }

        private fun result(at: LocalDateTime?, label: String, now: LocalDateTime): ReminderCommand? = when {
            at == null -> null
            !at.isAfter(now) -> Past(label)
            at.isAfter(now.plusDays(MAX_DAYS)) -> null
            else -> Set(at, label)
        }

        private val CLOCK = Regex("(?:at |for )?(\\d{1,2})(?::(\\d{2}))?(?: ?([ap]m))?")

        /**
         * One complete time phrase ("at 5 pm", "tomorrow at 9", "tonight", "on friday morning"),
         * or null when [w] is not one. The result may lie in the past: [result] decides.
         */
        internal fun resolve(w: String, now: LocalDateTime): LocalDateTime? {
            var t = w.trim()
            if (t.isEmpty()) return null
            var dayWord: String? = null
            var date: LocalDate? = null
            var part: String? = null
            // Words, in any order: [on|next] weekday, today, tomorrow, tonight, this morning ...
            val toks = t.split(' ').toMutableList()
            val kept = mutableListOf<String>()
            var i = 0
            while (i < toks.size) {
                val tok = toks[i]
                when {
                    tok == "tomorrow" -> { dayWord = tok; date = now.toLocalDate().plusDays(1) }
                    tok == "today" -> { dayWord = tok; date = now.toLocalDate() }
                    tok == "tonight" -> { dayWord = tok; part = "night"; date = now.toLocalDate() }
                    tok in WEEKDAYS -> {
                        dayWord = tok
                        val target = WEEKDAYS.getValue(tok)
                        var d = now.toLocalDate()
                        var add = ((target.value - d.dayOfWeek.value) + 7) % 7
                        if (add == 0 && toks.getOrNull(i - 1) == "next") add = 7
                        d = d.plusDays(add.toLong())
                        date = d
                    }
                    tok == "this" && toks.getOrNull(i + 1) in setOf("morning", "afternoon", "evening") -> {}
                    tok == "next" && toks.getOrNull(i + 1) in WEEKDAYS -> {}
                    tok == "on" && toks.getOrNull(i + 1) in WEEKDAYS -> {}
                    tok in setOf("morning", "afternoon", "evening", "night") -> {
                        part = tok
                        if (dayWord == null) { dayWord = "this"; date = now.toLocalDate() }
                    }
                    else -> kept += tok
                }
                i++
            }
            // A "this morning" style phrase needs its "this": bare "morning" alone is not a time.
            if (part != null && toks.none { it == "this" || it == "tomorrow" || it == "tonight" || it in WEEKDAYS }) return null
            t = kept.joinToString(" ")
            var time: LocalTime? = null
            when {
                t == "at noon" || t == "noon" -> time = LocalTime.NOON
                t == "at midnight" || t == "midnight" -> {
                    time = LocalTime.MIDNIGHT
                    if (date == null) date = now.toLocalDate().plusDays(1)
                }
                t.isNotEmpty() -> {
                    val m = CLOCK.matchEntire(t) ?: return null
                    val hasMarker = t.startsWith("at ") || t.startsWith("for ") || m.groupValues[2].isNotEmpty() || m.groupValues[3].isNotEmpty()
                    if (!hasMarker) return null // a bare "9" is not a time
                    var h = m.groupValues[1].toInt()
                    val min = m.groupValues[2].ifEmpty { "0" }.toInt()
                    val suffix = m.groupValues[3]
                    if (min > 59) return null
                    if (suffix.isNotEmpty()) {
                        if (h < 1 || h > 12) return null
                        h = h % 12 + if (suffix == "pm") 12 else 0
                    } else if (h > 23) {
                        return null
                    } else if (h in 1..12) {
                        h = ampm(h, min, part, dayWord, date, now)
                    }
                    time = LocalTime.of(h, min)
                }
            }
            if (time == null) {
                time = when {
                    part == "morning" -> MORNING
                    part == "afternoon" -> AFTERNOON
                    part == "evening" -> EVENING
                    part == "night" -> TONIGHT
                    dayWord == "tomorrow" || dayWord in WEEKDAYS -> MORNING
                    else -> return null // "today" alone has no time to go on
                }
                if (dayWord == "tonight") time = TONIGHT
            }
            val d = date ?: run {
                // Time only ("at 5 pm"): today if still ahead, else tomorrow.
                val today = now.toLocalDate().atTime(time)
                if (today.isAfter(now)) now.toLocalDate() else now.toLocalDate().plusDays(1)
            }
            val rolled = if (part == "night" && time.hour < 6 && d == now.toLocalDate() && date != null) d.plusDays(1) else d
            return rolled.atTime(time)
        }

        /** Hour 1..12 without am/pm to a 24 h hour. */
        private fun ampm(h: Int, min: Int, part: String?, dayWord: String?, date: LocalDate?, now: LocalDateTime): Int {
            when (part) {
                "morning" -> return h
                "afternoon", "evening", "night" -> return if (h == 12) (if (part == "night") 0 else 12) else h + 12
            }
            if ((date != null && date != now.toLocalDate()) || (dayWord != null && dayWord in WEEKDAYS)) {
                // A later day: 7 to 11 morning, 12 noon, 1 to 6 afternoon.
                return when (h) { in 7..11 -> h; 12 -> 12; else -> h + 12 }
            }
            // Today, or no day: the next time that reading comes round.
            val nowT = now.toLocalTime()
            val cands = listOf(LocalTime.of(h % 12, min), LocalTime.of(h % 12 + 12, min))
            return (cands.firstOrNull { it.isAfter(nowT) } ?: cands[0]).hour
        }

        /** "5 PM", "5:30 PM", "noon". */
        fun clock(t: LocalTime): String {
            if (t == LocalTime.NOON) return "noon"
            if (t == LocalTime.MIDNIGHT) return "midnight"
            val h = if (t.hour % 12 == 0) 12 else t.hour % 12
            val mm = if (t.minute == 0) "" else ":%02d".format(t.minute)
            return "$h$mm ${if (t.hour < 12) "AM" else "PM"}"
        }

        /** "at 5 PM", "tomorrow at 9 AM", "on Friday at 9 AM". */
        fun spokenWhen(at: LocalDateTime, now: LocalDateTime): String {
            val days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), at.toLocalDate())
            val c = clock(at.toLocalTime())
            val atc = "at $c"
            return when {
                days == 0L -> atc
                days == 1L -> "tomorrow $atc"
                days >= 7L -> "next ${at.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} $atc"
                else -> "on ${at.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} $atc"
            }
        }

        fun toLocal(ms: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDateTime =
            LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone)

        /** The directive phrase the assistant is asked to send. */
        const val DIRECTIVE_EXAMPLE = "remind me at 5 pm to call Sam"
    }
}

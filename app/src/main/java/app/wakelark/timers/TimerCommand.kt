package app.wakelark.timers

/**
 * Spoken timer commands, matched on the phone: "set a timer for twenty minutes for the
 * caulk", "five minute timer", "remind me in ten minutes to flip the steaks", "how much
 * time is left", "cancel the pasta timer". Timers must not depend on the model remembering,
 * and a kitchen timer should not wait on the network.
 *
 * Longer than [MAX_MS] is not a timer: "remind me in N hours/days to ..." is parsed by [ReminderCommand] (up to its MAX_DAYS); anything beyond goes to the assistant.
 * Pure Kotlin so the parsing has unit tests; [TimerManager] does the Android side.
 */
sealed class TimerCommand {
    /** [remind]: "remind me in ten minutes to flip the steaks", where [label] is the thing to do. */
    data class Set(val durationMs: Long, val label: String?, val remind: Boolean = false) : TimerCommand()
    /** [id]: "cancel timer 3", the number shown on its notification. */
    data class Cancel(val label: String?, val all: Boolean, val id: Int? = null, val withStopwatch: Boolean = false) : TimerCommand()
    data class Query(val label: String?) : TimerCommand()
    /** "Stop", "okay", "got it" right after a timer went off. Only acted on while one is ringing. */
    object Dismiss : TimerCommand()

    companion object {
        const val MAX_MS = 24 * 60 * 60 * 1000L

        private val ONES = mapOf(
            "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
            "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13,
            "fourteen" to 14, "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18,
            "nineteen" to 19,
        )
        private val TENS = mapOf("twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "ninety" to 90)

        private const val UNIT = "(hours?|hrs?|minutes?|mins?|seconds?|secs?)"
        private val COMPONENT = Regex("(\\d+(?:\\.\\d+)?)( and a half)? $UNIT( and a half)?\\b")
        private val LEAD = Regex("^(?:(?:hey )?isaac )?(?:can you |could you |would you |please )*")

        private val STOP_WORDS = setOf(
            "set", "start", "make", "put", "give", "me", "a", "an", "the", "my", "timer", "timers",
            "for", "of", "on", "called", "named", "labeled", "labelled", "please", "and", "new", "another", "up",
        )

        private val QUERY = listOf(
            Regex("^(?:how much time|how long|how many minutes)(?: is| do i have)? (?:left|remaining)(?: (?:on|for|in) (?:the |my )?(.+?))?(?: timer)?$"),
            Regex("^(?:what|which) timers? (?:do (?:i|you) have|are there|have i got)(?: left| running| set| going| live)?(?: right now)?$"),
            Regex("^how many timers?(?: do (?:i|you) have| are there| are)?(?: left| running| set| going| live)?(?: right now)?$"),
            Regex("^(?:how(?:'s| is) (?:the |my )?(.+? )?timer(?: doing)?)$"),
            Regex("^(?:what|which|any) timers?(?: are| do i have)?(?: running| set| going)?$"),
            Regex("^(?:list|check) (?:the |my )?timers?$"),
            Regex("^time left(?: on (?:the |my )?(.+?))?(?: timer)?$"),
        )
        private val CANCEL_ID = Regex("^(?:cancel|stop|delete|clear|turn off|kill|end|remove) timer (?:number )?(\\d+)$")
        private val TRAILING = Regex("(?: (?:please|now|thanks|thank you|isaac|right now))+$")
        private val CANCEL = Regex("^(?:cancel|stop|delete|clear|turn off|kill|end|remove)( all)?(?: of)?(?: the| my)?(?: (.+?))? timers?$")
        /** "Cancel all timers and the stopwatch": every timer, and the one stopwatch, in one go. */
        private val CANCEL_BOTH = Regex("^(?:cancel|stop|delete|clear|turn off|kill|end|remove|get rid of)(?: all)?(?: of)?(?: the| my)? timers? and(?: the| my)? stop ?watch(?:es)?$")
        private val DISMISS = Regex("^(?:stop|dismiss|okay|ok|got it|thanks|thank you|stop it|stop the alarm|done|i'm on it|on it)$")
        /**
         * "Stop" and "got it" after the alarm tone, and nothing wider: DISMISS also takes "okay",
         * "thanks" and "done", which are ordinary answers to the assistant. For a timer that has
         * not been spoken yet only these count.
         */
        private val STOP_ALARM = Regex("^(?:stop|stop it|stop the alarm|stop alarm|dismiss|dismiss it|got it)$")
        private val REMIND = Regex("^remind me in (.+?) (?:to|that|about) (.+)$")

        /** The words that answer a timer whose line has not been spoken yet. */
        fun isStopAlarm(utterance: String): Boolean =
            STOP_ALARM.matches(digits(norm(utterance).replace(LEAD, "").trim()).replace(TRAILING, "").trim())

        fun norm(s: String) = s.lowercase()
            .replace(Regex("(\\d)-(?=[a-z])"), "$1 ")
            .replace(Regex("[^a-z0-9.' ]"), " ")
            .replace(Regex("(?<!\\d)\\.|\\.(?!\\d)"), " ")
            .replace(Regex("\\s+"), " ").trim()

        /** Number words to digits: "twenty five minutes" -> "25 minutes", "an hour" -> "1 hour". */
        internal fun digits(s: String): String {
            var t = s.replace(Regex("\\bhalf (?:an |a )?hour\\b"), "30 minutes")
                .replace(Regex("\\ba couple(?: of)? (hours?|minutes?|seconds?)\\b"), "2 $1")
                .replace(Regex("\\b(?:a|an) (hour|minute|second)\\b"), "1 $1")
            val out = mutableListOf<String>()
            val words = t.split(' ')
            var i = 0
            while (i < words.size) {
                val w = words[i]
                val tens = TENS[w]
                if (tens != null) {
                    val next = words.getOrNull(i + 1)?.let { ONES[it] }
                    if (next != null && next < 10) { out += (tens + next).toString(); i += 2; continue }
                    out += tens.toString(); i++; continue
                }
                out += ONES[w]?.toString() ?: w
                i++
            }
            t = out.joinToString(" ")
            return t
        }

        /** Total of every "N unit" in [s], or null if there is none. */
        internal fun durationMs(s: String): Long? {
            var total = 0.0
            var found = false
            for (m in COMPONENT.findAll(s)) {
                found = true
                var n = m.groupValues[1].toDouble()
                if (m.groupValues[2].isNotEmpty() || m.groupValues[4].isNotEmpty()) n += 0.5
                val unit = m.groupValues[3]
                total += n * when {
                    unit.startsWith("h") -> 3_600_000.0
                    unit.startsWith("m") -> 60_000.0
                    else -> 1_000.0
                }
            }
            return if (found) total.toLong() else null
        }

        private fun cleanLabel(raw: String?): String? {
            val words = raw?.trim()?.split(' ')?.filter { it.isNotEmpty() && it !in STOP_WORDS }.orEmpty()
            return words.joinToString(" ").ifBlank { null }
        }

        fun parse(utterance: String): TimerCommand? {
            val s = digits(norm(utterance).replace(LEAD, "").trim()).replace(TRAILING, "").trim()
            if (s.isEmpty() || s.split(' ').size > 16) return null
            CANCEL_ID.matchEntire(s)?.let { return Cancel(null, all = false, id = it.groupValues[1].toInt()) }
            if (DISMISS.matches(s)) return Dismiss
            for (re in QUERY) re.matchEntire(s)?.let { return Query(cleanLabel(it.groupValues.getOrNull(1))) }
            if (CANCEL_BOTH.matches(s)) return Cancel(null, all = true, withStopwatch = true)
            CANCEL.matchEntire(s)?.let { m ->
                return Cancel(cleanLabel(m.groupValues[2]), all = m.groupValues[1].isNotEmpty())
            }
            REMIND.matchEntire(s)?.let { m ->
                val ms = durationMs(m.groupValues[1]) ?: return null
                if (ms < 1000 || ms > MAX_MS) return null
                return Set(ms, m.groupValues[2].trim(), remind = true)
            }
            if (!Regex("\\btimer\\b").containsMatchIn(s)) return null
            val ms = durationMs(s) ?: return null
            if (ms < 1000 || ms > MAX_MS) return null
            val rest = COMPONENT.replace(s, " ").replace(Regex("\\s+"), " ").trim()
            return Set(ms, cleanLabel(rest))
        }

        /** The one reply for "cancel all timers and the stopwatch": [timers] cancelled, [hadStopwatch] it was set. */
        fun cancelBothReply(timers: Int, hadStopwatch: Boolean): String = when {
            timers > 0 && hadStopwatch -> "Cancelled ${if (timers == 1) "1 timer" else "all $timers timers"} and cleared the stopwatch."
            timers > 0 -> "Cancelled ${if (timers == 1) "1 timer" else "all $timers timers"}. There is no stopwatch."
            hadStopwatch -> "Cleared the stopwatch. No timers are running."
            else -> "No timers are running and there is no stopwatch."
        }

        /** "1 hour 30 minutes", "20 minutes", "45 seconds". */
        fun spoken(ms: Long): String {
            val totalS = (ms + 500) / 1000
            val h = totalS / 3600
            val m = (totalS % 3600) / 60
            val sec = totalS % 60
            val parts = mutableListOf<String>()
            if (h > 0) parts += plural(h, "hour")
            if (m > 0) parts += plural(m, "minute")
            if (sec > 0 && h == 0L && m < 10) parts += plural(sec, "second")
            return parts.joinToString(" ").ifEmpty { "0 seconds" }
        }

        /** Time left, rounded the way a person would say it. */
        fun spokenLeft(ms: Long): String = when {
            ms <= 0 -> "no time"
            ms < 120_000 -> spoken((ms + 4_999) / 5_000 * 5_000)
            else -> "about " + spoken((ms + 30_000) / 60_000 * 60_000)
        }

        private fun plural(n: Long, unit: String) = if (n == 1L) "1 $unit" else "$n ${unit}s"
    }
}

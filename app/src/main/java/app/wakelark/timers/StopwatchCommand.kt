package app.wakelark.timers

import app.wakelark.util.SpokenText

/**
 * Spoken stopwatch commands, matched on the phone like timers: "start the stopwatch",
 * "lap", "how long has the stopwatch been running", "stop the stopwatch".
 *
 * Every phrase names the stopwatch, except "lap" and "split", which mean nothing else.
 * Bare "stop" is left alone: it dismisses a ringing timer. Pure Kotlin so the matching has
 * unit tests; [StopwatchManager] does the Android side.
 */
enum class StopwatchCommand {
    START, LAP, QUERY, STOP, RESET,
    /** "Delete the stopwatch": forget it, as the clear button on the Alarms & timers screen does. */
    CLEAR;

    companion object {
        /** A stopwatch left running stops itself after a day. */
        const val MAX_MS = 24 * 60 * 60 * 1000L

        private const val SW = "(?:the |my |a |an )?(?:stop ?watch|stop watch)"
        private const val PLEASE = "(?: please| now| thanks| thank you| isaac)*"

        private val RULES = listOf(
            RESET to Regex("^(?:reset|restart|zero) $SW$PLEASE$"),
            CLEAR to Regex("^(?:delete|remove|clear|get rid of|erase) $SW$PLEASE$"),
            START to Regex("^(?:start|begin|run|set|start up|kick off|fire up)(?: up)? $SW(?: running| going)?$PLEASE$|^$SW (?:start|go)$PLEASE$"),
            STOP to Regex("^(?:stop|end|finish|halt|kill|turn off|cancel) $SW$PLEASE$|^$SW stop$PLEASE$"),
            LAP to Regex("^(?:lap|split|lap time|split time|mark (?:a |the )?(?:lap|split)|take (?:a |the )?(?:lap|split)|new lap|next lap|$SW lap|lap (?:the |my )?(?:stop ?watch|stop watch))$PLEASE$"),
            QUERY to Regex(
                "^(?:how long has $SW been (?:running|going|on)|how long(?: is| on)? $SW|" +
                    "what(?:'s| is| does)? $SW(?: at| say| show| reading)?|(?:check|read)(?: me)? $SW|" +
                    "$SW(?: time| reading| status)?|how(?:'s| is) $SW(?: doing)?|time on $SW)$PLEASE$",
            ),
        )

        private val LEAD = Regex("^(?:(?:hey )?isaac )?(?:can you |could you |would you |please )*")

        fun norm(s: String) = SpokenText.norm(s)

        /** The command [utterance] is, or null when it is anything else. */
        fun parse(utterance: String): StopwatchCommand? {
            val said = norm(utterance).replace(LEAD, "").trim()
            if (said.isEmpty() || said.split(' ').size > 10) return null
            return RULES.firstOrNull { (_, re) -> re.matches(said) }?.first
        }

        /**
         * Elapsed time the way a person reads a stopwatch: "4.3 seconds", "1 minute 12
         * seconds", "2 hours 5 minutes 3 seconds". Tenths only under ten seconds, where they
         * matter.
         */
        fun spoken(ms: Long): String {
            if (ms < 10_000) {
                val tenths = (ms.coerceAtLeast(0) + 50) / 100
                val s = if (tenths % 10 == 0L) "${tenths / 10}" else "${tenths / 10}.${tenths % 10}"
                return if (s == "1") "1 second" else "$s seconds"
            }
            val totalS = ms / 1000
            val h = totalS / 3600
            val m = (totalS % 3600) / 60
            val sec = totalS % 60
            val parts = mutableListOf<String>()
            if (h > 0) parts += plural(h, "hour")
            if (m > 0) parts += plural(m, "minute")
            if (sec > 0) parts += plural(sec, "second")
            return parts.joinToString(" ")
        }

        private fun plural(n: Long, unit: String) = if (n == 1L) "1 $unit" else "$n ${unit}s"
    }
}

package app.wakelark.settings

import java.util.Locale

/**
 * "Reply length": how long an answer is by default, from a sentence or two up to a podcast of
 * half an hour or more. It is the DEFAULT only: a length asked for in the user's own words ("give me a ten
 * minute rundown", "just the short version") always wins on the server, and nothing is a hard cap. The
 * choice is stored as the stop's [id], never the slider position, so reordering or adding a stop later
 * cannot change what a stored value means. Sent to the server as `length=<id>` inside the `x-prefs`
 * header (settings/SpeechPrefs); the server has one rule per id (server/wakelark_bridge/replylength.py).
 *
 * Pure Kotlin, so the slider mapping, the header value and the spoken-command parser are table-tested.
 */
enum class ReplyLength(val id: String, val label: String, val spoken: String) {
    BRIEF("brief", "Brief", "a sentence or two"),
    SHORT("short", "Short", "about 30 seconds"),
    MEDIUM("medium", "Medium", "about 2 minutes"),
    LONG("long", "Long", "about 5 minutes"),
    VERY_LONG("very_long", "Very long", "about 15 minutes"),
    PODCAST("podcast", "Podcast", "30 to 60 minutes");

    /** The row's value text: "Medium, about 2 minutes". */
    val summary: String get() = "$label, $spoken"

    companion object {
        val DEFAULT = BRIEF

        /** Slider stops are 0 to [LAST_INDEX], in the order of [entries]. */
        val LAST_INDEX: Int get() = entries.size - 1

        fun fromId(id: String?): ReplyLength = entries.firstOrNull { it.id == id } ?: DEFAULT

        /** The stop at a slider position; a position out of range is clamped, never an error. */
        fun fromIndex(index: Int): ReplyLength = entries[index.coerceIn(0, LAST_INDEX)]

        fun indexOf(stop: ReplyLength): Int = entries.indexOf(stop)

        /** `length=medium`, the part of the `x-prefs` header this setting owns. */
        fun header(stop: ReplyLength): String = "length=${stop.id}"

        /** One step longer or shorter, stopping at the ends; null when already there. */
        fun step(from: ReplyLength, delta: Int): ReplyLength? {
            val i = indexOf(from) + delta
            return if (i in 0..LAST_INDEX) entries[i] else null
        }

        private val WORDS = entries.associateBy { norm(it.label) } + mapOf("longest" to PODCAST, "shortest" to BRIEF, "one sentence" to BRIEF)

        internal fun norm(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^a-z ]"), " ").replace(Regex("\\s+"), " ").trim()

        /** A stop named in words ("medium", "very long", "podcast"), or null. */
        fun fromWords(raw: String?): ReplyLength? = WORDS[norm(raw.orEmpty()).removePrefix("the ")]
    }
}

/**
 * A spoken change to the setting, through the same place as "open <setting>" in the service: "set reply length to
 * medium", "make replies longer", "shorter answers". The assistant's `[[do: set reply length to medium]]` takes this
 * path too. Only the plural forms ("replies", "answers", "responses"), the words "reply length" and the verbs
 * "talk/speak/reply/answer/respond longer|shorter|more|less" ([SPEAK], read as changing the default) match, so a
 * one-off "give me a longer answer" still goes to the assistant as a request for this answer.
 */
sealed class ReplyLengthCommand {
    data class SetTo(val stop: ReplyLength) : ReplyLengthCommand()
    data class Step(val delta: Int) : ReplyLengthCommand()

    companion object {
        private val LEAD = Regex("^(?:(?:ok|okay|so|hey|please) )*(?:(?:can|could|would|will) you )?(?:please )?")
        private val NOUN = "(?:reply|replies|answer|answers|response|responses)"
        private val SET = Regex("^(?:set|change|switch|put|make)(?: the| my| your)? (?:default )?(?:reply|answer|response) length(?: setting)?(?: to| at)? (.+)$")
        private val SET_PLURAL = Regex("^(?:set|change|switch|put|make)(?: the| my| your| all)? $NOUN (?:to|at|be) (.+)$")
        private val SET_PLAIN = Regex("^reply length (?:to |at )?(.+)$")
        private val PLURAL_STEP = Regex("^(?:make|keep|have|give me)(?: all| the| my| your)? $NOUN(?: a (?:bit|little|lot))?(?: much)? (longer|shorter|briefer|more detailed|more brief)$")
        private val COMPARATIVE_FIRST = Regex("^(?:i want |i would like |i d like )?(longer|shorter) (?:replies|answers|responses)$")
        private val SPEAK = Regex("^(?:talk|speak|reply|answer|respond) (?:for )?(longer|shorter|more|less)$")

        fun parse(utterance: String): ReplyLengthCommand? {
            val said = ReplyLength.norm(utterance).replace(LEAD, "").replace(Regex(" (?:please|for me|now|from now on|thanks)$"), "").trim()
            if (said.isEmpty()) return null
            (SET.matchEntire(said) ?: SET_PLAIN.matchEntire(said) ?: SET_PLURAL.matchEntire(said))?.let { m ->
                val raw = m.groupValues[1]
                ReplyLength.fromWords(raw)?.let { return SetTo(it) }
                return when (raw) { "longer", "more" -> Step(1); "shorter", "less" -> Step(-1); else -> null }
            }
            PLURAL_STEP.matchEntire(said)?.let { return Step(if (it.groupValues[1] in setOf("longer", "more detailed")) 1 else -1) }
            COMPARATIVE_FIRST.matchEntire(said)?.let { return Step(if (it.groupValues[1] == "longer") 1 else -1) }
            SPEAK.matchEntire(said)?.let { return Step(if (it.groupValues[1] in setOf("longer", "more")) 1 else -1) }
            return null
        }

        /** What is said back; [current] is the stop before the change. */
        fun reply(cmd: ReplyLengthCommand, current: ReplyLength): Pair<ReplyLength, String> = when (cmd) {
            is SetTo -> cmd.stop to (if (cmd.stop == current) "Reply length is already ${cmd.stop.summary}." else "Reply length is now ${cmd.stop.summary}.")
            is Step -> {
                val next = ReplyLength.step(current, cmd.delta)
                if (next == null) current to (if (cmd.delta > 0) "Replies are already as long as they go, ${current.summary}." else "Replies are already as short as they go, ${current.summary}.")
                else next to "Reply length is now ${next.summary}."
            }
        }
    }
}

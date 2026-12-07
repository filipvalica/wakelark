package app.wakelark.play

/**
 * "Open Spotify", "launch the calculator", "start the weather app": the named app opens.
 * [name] is the words after the verb, as said. [weak] is true for "start" and "run", which
 * are everyday words ("start the dishwasher"): when no app has that name those go to the
 * assistant, while a failed "open" or "launch" says so instead.
 *
 * Not here, so they go to the assistant as today: "open settings" and the app's own name (the
 * app never opens its own screens by voice), "open it", "open a new tab", and the things that
 * open but are not apps ("open the garage door"). Questions ("how do I open Spotify") do not
 * start with the verb. The stopwatch, timers, reminders and screenshots belong to their own
 * commands; with those switched off their words go to the assistant, not to an app.
 */
data class OpenAppCommand(val name: String, val weak: Boolean) {
    companion object {
        private val LEAD = Regex("^(?:(?:hey )?isaac )?(?:(?:ok|okay|so|hey) )*(?:(?:can|could|would|will) you |please |i want to |i'd like to |let's )*", RegexOption.IGNORE_CASE)
        private val VERB = Regex("^(open|launch|start|run|fire up)(?: up)? (.+)$", RegexOption.IGNORE_CASE)
        private val TAIL = Regex("(?: (?:please|for me|now|isaac|thanks|thank you|app|application))+$", RegexOption.IGNORE_CASE)
        private val NOT_AN_APP = Regex(
            "^(?:it|that|this|them|there|here|a|an|some|another|new|all|every|one|more|up|down|out|in|over|again|back|me|you|him|her|us|my own|your|its|their|our|his|her|the next|the previous|the last|the first)\\b|^(?:next|previous|last|latest|recent|first) ",
            RegexOption.IGNORE_CASE,
        )
        private val OPENS_BUT_NOT_AN_APP = Regex(
            "\\b(?:doors?|garage|gate|gates|windows?|blinds|curtains|shades|lid|jar|bottle|box|drawer|fridge|freezer|oven|dishwasher|trunk|hood|sunroof|tailgate|mouth|eyes|car|engine|heater|fan|lights?|tv)\\b",
            RegexOption.IGNORE_CASE,
        )
        private val OWN = Regex("^(?:the )?(?:(?:your|my|wakelark|isaac)(?: app)? )?(?:settings?|preferences|options)(?: app| page| screen| menu)?$|^(?:the )?(?:wakelark|isaac|you)(?: app)?$", RegexOption.IGNORE_CASE)
        private val OTHER_COMMANDS = Regex("^(?:the )?(?:stopwatch|timers?|reminders?|screenshots?|camera mode|navigation|directions|call|calls|text|texts)$", RegexOption.IGNORE_CASE)

        private val APP_CALLED = Regex("^(?:(?:an?|the|my) )?(?:app|application) (?:called|named) ", RegexOption.IGNORE_CASE)
        private val THE_APP = Regex("^the (?:app|application) (?!store\\b)", RegexOption.IGNORE_CASE)

        /** "the app called AI", "an app called X", "the app rainbow": the words are about the app, not part of its name. */
        internal fun stripAppWords(name: String): String = name.replace(APP_CALLED, "").replace(THE_APP, "")

        fun parse(utterance: String): OpenAppCommand? {
            val said = utterance.replace('’', '\'').replace(Regex("[^\\p{L}\\p{N}' &\\-.]"), " ").replace(Regex("\\s+"), " ").trim().replace(LEAD, "").trim()
            val m = VERB.matchEntire(said) ?: return null
            val verb = m.groupValues[1].lowercase()
            val name = m.groupValues[2].replace(TAIL, "").let { stripAppWords(it) }.replace(Regex("^(?:the |my )+", RegexOption.IGNORE_CASE), "").trim().trimEnd('.')
            if (name.isEmpty() || name.split(' ').size > 5 || AppMatcher.words(name).isEmpty()) return null
            if (NOT_AN_APP.containsMatchIn(name) || OWN.matches(name) || OTHER_COMMANDS.matches(name)) return null
            if (OPENS_BUT_NOT_AN_APP.containsMatchIn(name)) return null
            return OpenAppCommand(name, weak = verb == "start" || verb == "run")
        }

        /**
         * No app matched. A failed "open" with a short name says so ("I couldn't find an app called X");
         * "start" and "run" and any name of three or more words ("open the file I sent", "open the pull
         * request") are sentences for the assistant.
         */
        fun noMatchGoesToAssistant(cmd: OpenAppCommand): Boolean = cmd.weak || AppMatcher.words(cmd.name).size >= 3

        fun report(label: String) = "Opening $label."
        fun noMatch(name: String) = "I couldn't find $name."
        fun closeQuestion(a: String, b: String) = "Did you mean $a or $b?"
    }
}

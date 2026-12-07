package app.wakelark.navigation

/**
 * "Nearest gas station", "find a pharmacy near me", "coffee shops nearby", "where's the closest
 * hardware store": a search in Google Maps around the phone, run on the phone itself so no
 * location goes anywhere. Used when [app.wakelark.location.LocationResolver.assistantHandlesNearby] says the phone
 * keeps the search (no-access mode, or Send with no fresh fix and no spoken place); otherwise the words go to the assistant.
 *
 * [what] is the thing searched for, as said ("gas stations"). Whole sentence only, and the place
 * word must look like a thing to find, so "is there anything nearby" and "call the nearest
 * relative" stay with the assistant. Pure Kotlin; [MapsLauncher] does the Android side.
 */
data class NearbyCommand(val what: String) {
    companion object {
        private const val TAIL = "(?: please| now| for me| isaac| thanks| thank you)*"
        private const val NEAR = "(?: (?:near me|nearby|close by|around here|near here|close to me|around me|near by))"
        /** After "nearest X" only: "the nearest bank to me". Never after a bare X ("listen to me"). */
        private const val NEAREST_END = "(?: (?:near me|nearby|close by|around here|near here|close to me|around me|near by|to me|from me|from here))"
        private const val DET = "(?:(?:the|a|an|some|any|my) )?"
        private const val NEARLY = "(?:nearest|closest|nearby|near by)"

        /** "(find|take me to|...) the nearest X", "where's the closest X", "nearest X". */
        private val NEAREST = Regex(
            "^(?:(?:find|show|get|search for|look for|locate|give|take|drive|navigate to|directions to|where(?:'s| is| are)|what(?:'s| is| are)|how do i get to|is there|are there) )?" +
                "(?:(?:me )?(?:to |the way to )?)?$DET$NEARLY (.+?)$NEAREST_END?$TAIL$",
        )

        /** "find a X near me", "show me X nearby", "are there any X around here". */
        private val VERB_NEAR = Regex(
            "^(?:find|show|get|search for|look for|locate|give|are there any|is there an?|is there|are there|where can i (?:find|get|buy)|where do i find) " +
                "(?:me )?$DET(.+?)$NEAR$TAIL$",
        )

        /** "pizza near me", "coffee shops nearby". */
        private val BARE = Regex("^(.+?)(?: (?:near me|nearby|close by|near here|close to me|near by))$TAIL$")

        /** Words that start a sentence that is not a thing to find. */
        private val NOT_A_THING = Regex(
            "^(?:what|who|how|why|when|which|is|are|do|does|did|can|could|would|will|should|call|text|message|remind|set|play|read|tell|ask|say|turn|open|start|stop|" +
                "cancel|find|show|get|search|give|locate|look|wait|stay|stand|sit|walk|run|listen|talk|speak|come|hang|hold|keep|check|be|see|hear|sleep|pause|skip|resume|start|go|put|wake|take|drive|walk|navigate|remember|where|i|we|you|it|that|this|there|anything|something|anyone|someone|anybody|everything)\\b",
        )
        private val PRONOUN = Regex("^(?:me|you|it|him|her|them|us|here|there|one|ones|thing|things|anything|something|everything|place|places)$")

        /**
         * A verb inside the thing, or "mom's" / "he's" in front of "nearby": a statement ("the kids
         * are nearby"), not a search. Business names like "Wendy's" still pass.
         */
        private val STATEMENT = Regex("\\b(?:is|are|was|were|am|be|been)\\b|'re\\b|'m\\b|\\b(?:he|she|it|that|there|who|what|where|mom|dad|mum|mommy|daddy|grandma|grandpa)'s\\b")

        private fun clean(raw: String): String? {
            val x = raw.replace(Regex("^(?:the |a |an |some |any |my )+"), "").trim()
            if (x.isEmpty() || x.split(' ').size > 5 || PRONOUN.matches(x) || NOT_A_THING.containsMatchIn(x)) return null
            return x
        }

        /** The nearby search [utterance] asks for, or null when it is anything else. */
        fun parse(utterance: String): NearbyCommand? {
            val said = NavigationCommand.norm(utterance)
                .replace(NavigationCommand.LEAD, "").trim()
            if (said.isEmpty() || said.split(' ').size > 10) return null
            NEAREST.matchEntire(said)?.let { m -> clean(m.groupValues[1])?.let { return NearbyCommand(it) } }
            VERB_NEAR.matchEntire(said)?.let { m -> clean(m.groupValues[1])?.let { return NearbyCommand(it) } }
            BARE.matchEntire(said)?.let { m -> if (!STATEMENT.containsMatchIn(m.groupValues[1])) clean(m.groupValues[1])?.let { return NearbyCommand(it) } }
            return null
        }

        /** The spoken report, once. */
        fun report(what: String) = "Showing ${plural(what)} near you in Maps."

        private val COORDS = Regex(" (?:near|around|at) -?\\d{1,3}(?:\\.\\d+)?,\\s?-?\\d{1,3}(?:\\.\\d+)?$")

        /**
         * The line for a search: "Showing gas stations near you in Maps." around the phone, or around a place named in
         * the words ("gas station near 62701", "gas station in Austin"); coordinates are never read out.
         */
        fun lineFor(what: String, namedPlace: Boolean): String {
            val w = what.trim()
            return when {
                COORDS.containsMatchIn(w) -> "Showing ${plural(w.replace(COORDS, ""))} near that spot in Maps."
                namedPlace || w.contains(" near ") || w.contains(" in ") -> "Maps is showing ${plural(w)}."
                else -> report(w)
            }
        }

        /** "gas station" -> "gas stations", "pharmacy" -> "pharmacies": the spoken line only, never the search. */
        fun plural(what: String): String {
            val m = Regex("^(.*?)( (?:near|in|around|at) .*)?$").matchEntire(what.trim()) ?: return what
            val w = m.groupValues[1]
            val head = when {
                w.isEmpty() || w.endsWith("s") -> w
                w.length > 2 && w.endsWith("y") && w[w.length - 2] !in "aeiou" -> w.dropLast(1) + "ies"
                w.endsWith("ch") || w.endsWith("sh") || w.endsWith("x") -> w + "es"
                else -> w + "s"
            }
            return head + m.groupValues[2]
        }

        /** Maps search around the phone's own position (geo:0,0 with a query is how every maps app does it). */
        fun geoUri(what: String) = "geo:0,0?q=${NavigationCommand.encode(what)}"

        /** The browser, when no maps app is installed. */
        fun webUri(what: String) = "https://www.google.com/maps/search/?api=1&query=${NavigationCommand.encode(what)}"
    }
}

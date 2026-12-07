package app.wakelark.navigation

import java.net.URLEncoder

/**
 * "Navigate to the hardware store", "directions to 12 Main Street", "take me home", "walking
 * directions to the park" (requested 2026-10-27 18:15): Google Maps navigation started from
 * the phone. [place] is the words as said; Maps resolves them, including its saved "home" and
 * "work".
 *
 * Every pattern is the whole sentence and needs "to" plus a place, so "how do I navigate this
 * menu", "take me through the recipe" and "directions for the cake" stay with the assistant.
 * The walkthrough's own words ("take me to the next step", "take me back to the start") are
 * not places. Pure Kotlin so the matching has unit tests; [MapsLauncher] does the Android side.
 */
data class NavigationCommand(val place: String, val mode: Mode) {
    /** Google Maps' navigation modes: d drive, w walk, b bicycle. */
    enum class Mode(val maps: String, val web: String, val spoken: String) {
        DRIVE("d", "driving", "Navigating"),
        WALK("w", "walking", "Walking directions"),
        BIKE("b", "bicycling", "Cycling directions"),
    }

    companion object {
        private const val TAIL = "(?: please| now| for me| isaac| thanks| thank you)*"
        private const val APP = "(?: (?:in|on|with|using) (?:google )?maps)?"
        private const val BY = "(?: (?:on foot|by foot|walking|by bike|by bicycle|cycling|by car|driving))?"

        private val WALK_WORDS = Regex("^(?:walk|walking|on foot|by foot)$")
        private val BIKE_WORDS = Regex("^(?:bike|bicycle|cycling|cycle|biking|by bike|by bicycle)$")

        /** "(walking) directions to X", "navigate to X", "take me to X", "drive me to X", "walk me to X". */
        private val TO = Regex(
            "^(?:(?:open (?:google )?maps and )?(?:start )?(?:navigate|navigation|navigating)|" +
                "(?:get |give me |show me |i need |i want )?(?:(walking|walk|driving|cycling|bike|bicycle|biking) )?directions|" +
                "(?:take|drive|route) me|(walk) me|show me the way|how do i (?:drive|walk) (?:there )?)" +
                "(?: back)? (?:to|towards?) (.+?)$BY$APP$TAIL$",
        )
        /** "take me home", "navigate home", "directions home", "drive me home". */
        private val HOME = Regex(
            "^(?:(?:take|drive|walk|bring|get) me|navigate|navigation|(?:get |give me )?directions)(?: back)? (home)$BY$APP$TAIL$",
        )

        /**
         * What follows "to" in the walkthrough, the player, the app or the screen: never a place.
         * Whole-place matches only: the earlier prefix match also refused
         * real places ("the car wash", "Top Golf", "the next gas station", "kitchen supply").
         */
        private val NOT_A_PLACE = Regex(
            "^(?:(?:the |my |your |this |that |a )?(?:next|previous|last|first|final|other|following) " +
                "(?:step|steps|part|bit|section|page|pages|chapter|track|song|slide|item|line|paragraph|question|answer|message|photo|picture|video|one|ones|thing|stage|lesson|episode)" +
                "|(?:the |my |your |this |that |a )?(?:step|steps|part|bit|section|page|chapter|menu|settings|setting|screen|app|website|site|tab|link|recipe|list|" +
                "instructions|video|song|track|album|playlist|question|answer|message|text|chat|conversation|photo|picture|camera|stopwatch|timer|task|" +
                "car|truck|van|bike|bed|sleep|bathroom|toilet|kitchen|bedroom|living room|garage)(?: page| screen| tab| menu| section| app)?" +
                "|(?:the |my |your |this |that )?(?:start|beginning|top|end|bottom|middle)(?: of (?:the |this |that )?(?:page|list|recipe|screen|song|track|video|chapter|menu|instructions|message|text|document|playlist|book|file))?" +
                "|(?:it|that|this|them|there|here|me|you|him|her))$",
        )

        /**
         * A place never starts with one of these: "directions to make pancakes", "directions to
         * assemble the crib" are recipes and chores, not destinations. "work" and "home" are
         * not here on purpose: they are places.
         */
        private val STARTS_WITH_VERB = Regex(
            "^(?:make|bake|cook|assemble|build|install|fix|set|use|do|get|go|be|play|find|how|put|change|replace|repair|clean|create|write|read|learn|" +
                "cut|fold|plant|grow|paint|wire|connect|turn|run|try|see|have|let|tell|ask|say|buy|sell|mix|stir|boil|fry|roast|grill|prepare|eat|drink|" +
                "relax|feel|think|understand|solve|remember|forget|become|win|lose|save|plan|send|move|hold|carry)\\b",
        )

        /**
         * A "place" that is about a setting is never a destination (2026-11-05 14:17: the assistant answered a
         * request for a setting with navigation wording and Maps opened on a store). Settings are opened by
         * SettingsOpenCommand; navigation comes only from an explicit navigate request to a real place.
         */
        private val ABOUT_A_SETTING = Regex("(?:^|\\s)(?:settings?|preferences?|prefs|options) |(?:^|\\s)(?:settings?|preferences?|prefs)$|\\b(?:where i can|where you can|where to) (?:set|change|choose|select|pick)\\b")

        internal val LEAD = Regex("^(?:(?:hey )?isaac )?(?:(?:ok|okay|so|hey) )*(?:can you |could you |would you |will you |please |i want to |i'd like to |let's )*")

        /**
         * Lowercased, punctuation spread out. Unicode letters and digits stay: "Montréal" and
         * "Zürich" reach Maps as spoken, not as "montr al" (final review, 2026-10-29). Every
         * pattern here is ASCII, so the accents change nothing about what matches.
         */
        fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}' ,.\\-#&]"), " ").replace(Regex("[,.]+(?= |$)"), " ")
            .replace(Regex("\\s+"), " ").trim()

        /** The navigation [utterance] asks for, or null when it is anything else. */
        fun parse(utterance: String, fromAssistant: Boolean = false): NavigationCommand? {
            val said = norm(utterance).replace(LEAD, "").trim()
            // The assistant's own "navigate to <name, full address>" can run long; a spoken request cannot.
            val maxWords = if (fromAssistant) 40 else 16
            if (said.isEmpty() || said.split(' ').size > maxWords) return null
            HOME.matchEntire(said)?.let { return NavigationCommand("home", modeOf(said, if (said.startsWith("walk")) "walk" else null)) }
            val m = TO.matchEntire(said) ?: return null
            val place = m.groupValues[3].trim()
            if (place.isEmpty() || place.split(' ').size > maxWords - 6 || NOT_A_PLACE.matches(place) || ABOUT_A_SETTING.containsMatchIn(place) || (!fromAssistant && STARTS_WITH_VERB.containsMatchIn(place))) return null
            // "Take me to my car" is the parking spot (ParkingCommand), routed before this; and
            // "home" / "work" stay as said so Maps uses its own saved places.
            val word = m.groupValues[1].ifEmpty { m.groupValues[2] }
            return NavigationCommand(place, modeOf(said, word))
        }

        private fun modeOf(said: String, word: String?): Mode = when {
            word != null && WALK_WORDS.matches(word) -> Mode.WALK
            word != null && BIKE_WORDS.matches(word) -> Mode.BIKE
            Regex(" (?:on foot|by foot|walking)(?: (?:in|on|with|using) (?:google )?maps)?(?: please| now| for me)*$").containsMatchIn(said) -> Mode.WALK
            Regex(" (?:by bike|by bicycle|cycling)(?: (?:in|on|with|using) (?:google )?maps)?(?: please| now| for me)*$").containsMatchIn(said) -> Mode.BIKE
            else -> Mode.DRIVE
        }

        /** URL-encoded with %20 for spaces: "+" is only a space in form data, and Maps' schemes are not. */
        fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

        /** Google Maps turn-by-turn: opened in the Maps app. */
        fun navigationUri(destination: String, mode: Mode) = "google.navigation:q=${encode(destination)}&mode=${mode.maps}"

        /** Any maps app: a search for the place, without starting navigation. */
        fun geoUri(destination: String) = "geo:0,0?q=${encode(destination)}"

        /** The browser, when no maps app is installed: Google's documented directions URL. */
        fun webUri(destination: String, mode: Mode) =
            "https://www.google.com/maps/dir/?api=1&destination=${encode(destination)}&travelmode=${mode.web}"
    }
}

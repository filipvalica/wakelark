package app.wakelark.location

/**
 * A place named in the request: "weather in 62701", "weather in Austin, Texas", "nearest gas
 * station in Springfield", "weather at home". It beats the Location setting for that request.
 * Only requests that depend on a place are read for one, so "put it in the garage" never becomes
 * a place. Mirrors the bridge's locationresolve.py (same table in both test suites).
 */
object SpokenPlace {
    /** Returned for "at home": the fixed place when one is set. */
    const val HOME = "home"

    private val NEEDS = Regex(
        "\\b(?:weather|forecast|temperature|rain(?:ing)?|snow(?:ing)?|umbrella|humid(?:ity)?|" +
            "nearest|closest|nearby|near me|near here|around here|close by|close to me|around me|" +
            "how far|open now|where am i|my location|" +
            "gas stations?|pharmac(?:y|ies)|hardware stores?|coffee shops?|restaurants?|grocery stores?|" +
            "atms?|hospitals?|urgent care)\\b",
        RegexOption.IGNORE_CASE,
    )
    private const val PREP = "(?:in|for|at|near|around|by|of)"
    // The recognizer writes a spoken zip as a number: "weather in 10,001" (2026-11-05 rig run). Accept "10,001" and "10 001".
    private val ZIP = Regex("\\b$PREP\\s+(\\d{2}[, ]?\\d{3})(?:-\\d{4})?(?![\\d,])", RegexOption.IGNORE_CASE)
    private val HOME_RE = Regex("\\b(?:at|near|around|for|in)\\s+(?:my\\s+)?(?:home|house)\\b", RegexOption.IGNORE_CASE)
    private val PREP_AT = Regex("\\b$PREP\\s+", RegexOption.IGNORE_CASE)
    private val REST = Regex("^([A-Za-z][A-Za-z.'\\-]*(?:[ ,]+[A-Za-z][A-Za-z.'\\-]*){0,5})\\s*[?.!]*\\s*$")
    private val TAIL = Regex(
        "(?:[ ,]+(?:right now|now|today|tonight|tomorrow|this (?:morning|afternoon|evening|week|weekend)|" +
            "please|thanks|thank you|on (?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)|" +
            "open now|open|nearby|like|is it|will it|going to|be))+$",
        RegexOption.IGNORE_CASE,
    )
    private val NOT_PLACE_FIRST = setOf(
        "the", "a", "an", "my", "our", "your", "this", "that", "these", "those", "here", "there", "town", "case",
        "general", "order", "time", "terms", "front", "back", "me", "us", "it", "them", "him", "her",
        "which", "what", "where", "when", "how", "any", "some", "every", "each", "all", "no", "on", "out",
        "about", "most", "least", "need", "fact", "short", "total", "area", "range", "reach", "walking",
        "driving", "like", "good", "bad", "best", "worst", "now", "today", "tomorrow", "tonight",
    )

    /** True for a request that depends on where the user is (weather, nearest X). */
    fun needsLocation(text: String?): Boolean = !text.isNullOrBlank() && NEEDS.containsMatchIn(text)

    /** The place spoken in [text]: a zip code, "City, State", "City State", "City", or [HOME]; else null. */
    fun extract(text: String?): String? {
        if (text.isNullOrBlank() || !needsLocation(text)) return null
        val t = text.trim()
        ZIP.find(t)?.let { return it.groupValues[1].replace(",", "").replace(" ", "") }
        if (HOME_RE.containsMatchIn(t)) return HOME
        for (pm in PREP_AT.findAll(t)) {
            val m = REST.find(t.substring(pm.range.last + 1)) ?: continue
            val raw = TAIL.replace(m.groupValues[1], "").trim(' ', ',')
            val words = raw.split(Regex("[ ,]+")).filter { it.isNotEmpty() }
            if (words.isEmpty() || words[0].lowercase() in NOT_PLACE_FIRST || raw.length > 60) continue
            if (raw.contains(',')) {
                val city = raw.substringBefore(',').trim().split(Regex("\\s+")).joinToString(" ")
                val rest = raw.substringAfter(',').replace(',', ' ').trim().split(Regex("\\s+")).joinToString(" ")
                return "$city, $rest"
            }
            return words.joinToString(" ")
        }
        return null
    }
}

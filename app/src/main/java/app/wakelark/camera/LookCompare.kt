package app.wakelark.camera

/**
 * "This one or the one before?" The look is sent with the last answered
 * frame in front of the live one (the look call's several-frames form plus `compare: true`, so the
 * model knows which picture is which). Only the words decide; with no earlier frame, or one of
 * another shape, the question is an ordinary look.
 */
object LookCompare {
    private val EARLIER = "(?:the |that )?(?:one |ones )?(?:before|previous|last|earlier|other)(?: one| ones| time)?"
    private val ASKS = Regex(
        "\\b(?:(?:this|that|these|it) (?:one |ones )?(?:or|versus|vs\\.?|against|than|to|with) $EARLIER" +
            "|compar(?:e|ed|ing) (?:this |that |it )?(?:with|to|against|and) $EARLIER" +
            "|(?:better|cheaper|bigger|smaller|different|same) (?:than|as|from) $EARLIER" +
            "|$EARLIER (?:or|versus|vs\\.?) (?:this|that|these|it)\\b" +
            "|(?:go back to|back to) (?:the )?(?:one )?(?:before|previous|last|earlier)(?: one)?)",
        RegexOption.IGNORE_CASE,
    )

    fun asks(text: String): Boolean = ASKS.containsMatchIn(text)

    /** The earlier frame to send with the live one, or null: none kept, or not the live frame's size (the phone turned). */
    fun <T> earlier(text: String, last: T?, sameShape: (T) -> Boolean): T? = last?.takeIf { asks(text) && sameShape(it) }
}

package app.wakelark.util

/**
 * The one cleaner for spoken words before a voice-command parser matches them: lower case,
 * anything but a-z, digits (unless [digits] is false), apostrophes and spaces becomes a space,
 * and runs of spaces collapse to one. The patterns are compiled once, not on every utterance.
 */
object SpokenText {
    private val NOT_WORD = Regex("[^a-z0-9' ]")
    private val NOT_LETTER = Regex("[^a-z' ]")
    private val SPACES = Regex("\\s+")

    fun norm(s: String, digits: Boolean = true): String =
        s.lowercase().replace(if (digits) NOT_WORD else NOT_LETTER, " ").replace(SPACES, " ").trim()
}

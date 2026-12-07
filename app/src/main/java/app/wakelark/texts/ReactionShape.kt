package app.wakelark.texts

/**
 * What a message notification looked like, without what it said, so the reaction table in
 * [MessageSpeech] can be checked against real notifications from the phone's own log.
 *
 * The log line carries only: the Unicode codepoints of every emoji, a shape in which each run of
 * ordinary words is replaced by its word count, a short list of function words that reaction
 * texts use ("reacted", "liked", "to"), the codepoints of any quote marks, and whether
 * [MessageSpeech.reaction] recognised the text. Never the words themselves: the debug log can be
 * uploaded to the server.
 *
 *     reaction-shape: liked U+201C<5 words>U+201D | emoji: none | matched=true
 *     reaction-shape: reacted E to U+201C<3 words>U+201D | emoji: U+1F44D | matched=true
 */
object ReactionShape {

    /** Words that reaction texts are built from. Anything else counts as content and is only counted. */
    private val VERBS = setOf("reacted", "liked", "loved", "disliked", "laughed", "emphasized", "questioned", "removed")

    private val KEPT = VERBS + setOf("a", "an", "to", "with", "at", "from", "your", "message", "photo", "reaction")

    private val QUOTES = "\"“”„‘’'«»".toSet()

    private val EMOJI_CP = Regex("[${MessageSpeech.EMOJI_CLASS}${MessageSpeech.EMOJI_JOINERS}]")

    private fun isEmojiCp(cp: Int): Boolean = EMOJI_CP.matches(String(Character.toChars(cp)))

    /** Codepoints like "U+1F44D U+FE0F" in order of appearance, empty when the text has no emoji. */
    fun emojiCodepoints(body: String): List<String> {
        val out = mutableListOf<String>()
        var i = 0
        while (i < body.length) {
            val cp = body.codePointAt(i)
            if (isEmojiCp(cp)) out += "U+" + cp.toString(16).uppercase().padStart(4, '0')
            i += Character.charCount(cp)
        }
        return out
    }

    /** True when the text is worth a log line: it has emoji, or starts like a reaction. */
    fun isCandidate(body: String): Boolean {
        val first = body.trim().substringBefore(' ').lowercase().trim { !it.isLetter() }
        return emojiCodepoints(body).isNotEmpty() || first in VERBS || MessageSpeech.reaction(body) != null
    }

    /** The shape of [body] with its words counted, not shown. Emoji become "E", quote marks their codepoints. */
    fun shape(body: String): String {
        val parts = mutableListOf<String>()
        var words = 0
        var inQuote = false
        fun flush() { if (words > 0) { parts += "<$words word${if (words == 1) "" else "s"}>"; words = 0 } }
        val text = body.trim()
        var i = 0
        val token = StringBuilder()
        fun endToken() {
            if (token.isEmpty()) return
            val w = token.toString().trim { !it.isLetter() }.lowercase()
            token.setLength(0)
            if (w in KEPT && !inQuote) { flush(); parts += w } else words++
        }
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val len = Character.charCount(cp)
            when {
                isEmojiCp(cp) -> {
                    endToken()
                    // Variation selectors and joiners belong to the emoji before them.
                    if (cp != 0xFE0F && cp != 0x200D && cp !in 0x1F3FB..0x1F3FF) { flush(); if (parts.lastOrNull() != "E") parts += "E" }
                }
                // An apostrophe inside a word ("don't") is part of the word, not a quote mark.
                (cp == 0x27 || cp == 0x2019) && token.isNotEmpty() && i + len < text.length && text[i + len].isLetter() -> token.appendCodePoint(cp)
                cp < 0x10000 && text[i] in QUOTES -> {
                    endToken(); flush(); inQuote = !inQuote
                    parts += "U+" + cp.toString(16).uppercase().padStart(4, '0')
                }
                Character.isWhitespace(cp) -> endToken()
                else -> token.appendCodePoint(cp)
            }
            i += len
        }
        endToken(); flush()
        return parts.joinToString(" ")
    }

    /** The whole log line for [body], or null when the text is an ordinary message that needs none. */
    fun logLine(body: String): String? {
        if (body.isBlank() || !isCandidate(body)) return null
        val emoji = emojiCodepoints(body)
        return "reaction-shape: ${shape(body)} | emoji: ${if (emoji.isEmpty()) "none" else emoji.joinToString(" ")} | matched=${MessageSpeech.reaction(body) != null}"
    }
}

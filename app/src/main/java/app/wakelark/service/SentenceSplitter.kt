package app.wakelark.service

/**
 * Streaming sentence splitter for TTS.
 *
 * Appends incoming chunks to an internal buffer and emits complete sentences
 * (terminated by `.`, `?`, or `!`) as soon as the terminator is seen.
 *
 * Does NOT split on:
 * - Abbreviations like "Dr."  (preceded by upper+lower, followed by space+upper)
 * - Decimals like "3.5"       (digit immediately before AND after the dot)
 * - Anything inside a [[...]] tag
 */
class SentenceSplitter {

    private var buffer = ""

    /**
     * Append [chunk] to the internal buffer and return any sentences that were
     * completed by this chunk.  A sentence terminator (`.` `?` `!`) counts only
     * when it is NOT part of an abbreviation or decimal number.
     */
    fun feed(chunk: String): List<String> {
        if (chunk.isEmpty() || chunk.all { it.isWhitespace() }) return emptyList()

        buffer += chunk
        val result = mutableListOf<String>()

        var i = 0
        while (i < buffer.length) {
            val c = buffer[i]
            when {
                c == '.' || c == '?' || c == '!' -> {
                    if (!isSentenceTerminator(i)) {
                        // Not a sentence boundary — skip past this dot/char.
                        i++
                        continue
                    }
                    // Valid terminator found — extract the sentence.
                    var end = i + 1
                    while (end < buffer.length && buffer[end] == ' ') end++
                    result.add(buffer.substring(0, end).trimEnd())
                    buffer = buffer.substring(end)
                    i = 0
                }
                else -> i++
            }
        }

        return result
    }

    /** Return whatever remains in the buffer — useful at end-of-stream. */
    fun flush(): List<String> {
        val trimmed = buffer.trim()
        buffer = ""
        return if (trimmed.isEmpty()) emptyList() else listOf(trimmed)
    }

    // -- helpers ---------------------------------------------------------------

    /** The dot at [pos] closes a one-letter token: "a." of "a.m.", "S." of "U.S.", or an initial. */
    private fun endsShortToken(pos: Int): Boolean {
        var start = pos
        while (start > 0 && buffer[start - 1].isLetter()) start--
        val letters = pos - start
        return letters == 1
    }

    /** True when [pos] points to a real sentence boundary, not an abbreviation or decimal. */
    private fun isSentenceTerminator(pos: Int): Boolean {
        // Never inside a [[...]] tag ("[[audio: my prep. podcast.mp3]]", "[[do: ...]]"): a tag cut in two is not stripped and is
        // read aloud. An unclosed "[[" holds the rest until "]]" arrives or the stream is flushed (v67).
        val open = buffer.lastIndexOf("[[", pos)
        if (open >= 0 && buffer.indexOf("]]", open).let { it < 0 || it > pos }) return false
        val c = buffer[pos]
        if (c != '.') return true  // ? and ! are always terminators

        // A dot followed directly by a letter is inside a token ("a.m", "e.g", "U.S"), never a sentence end.
        // The v51 drive read "7 a.m." as "7 a." + "m.", and the engine spoke the letters one by one.
        if (pos + 1 < buffer.length && buffer[pos + 1].isLetter()) return false

        // A dot that ends the buffer after a one-letter token ("a.", "p.", "S.") may be the first dot of
        // "a.m." whose rest is in the next chunk: held until more text arrives (or flush()).
        if (pos + 1 >= buffer.length && endsShortToken(pos)) return false

        // A dot that ends the buffer right after a digit may be the point of "1.3" whose digits arrive in the
        // next chunk ("is 1." then "3."): held until more text arrives (or flush()). The v52 drive spoke "one, pause, three".
        if (pos + 1 >= buffer.length && pos > 0 && buffer[pos - 1].isDigit()) return false

        // The closing dot of a dotted token ("a.m.", "p.m.", "U.S.") followed by a lowercase word goes on.
        if (pos >= 3 && buffer[pos - 1].isLetter() && buffer[pos - 2] == '.' && buffer[pos - 3].isLetter()) {
            var j = pos + 1
            while (j < buffer.length && buffer[j] == ' ') j++
            if (j >= buffer.length || buffer[j].isLowerCase()) return false  // next word not here yet, or lowercase
        }

        // Decimal number: digit immediately before AND after the dot.
        if (pos > 0 && pos + 1 < buffer.length &&
                buffer[pos - 1].isDigit() && buffer[pos + 1].isDigit()) {
            return false
        }

        // Abbreviation: two-letter pattern like "Dr." — uppercase+lowercase before dot,
        // followed by space+uppercase (next word). Covers two-letter titles: Dr., Mr., St., Ms. (not longer ones like Prof.)
        if (pos >= 2 && buffer[pos - 2].isUpperCase() && buffer[pos - 1].isLowerCase()) {
            val afterSpace = pos + 1 < buffer.length && buffer[pos + 1] == ' '
            val atEnd = pos + 1 >= buffer.length
            if (afterSpace || atEnd) {
                val nextUpper = afterSpace && pos + 2 < buffer.length &&
                        buffer[pos + 2].isUpperCase()
                if (nextUpper) return false
            }
        }

        // Single-letter abbreviation: uppercase letter before dot, followed by space+uppercase.
        // Covers "A.", "I.", etc.
        if (pos > 0 && buffer[pos - 1].isUpperCase()) {
            val afterSpace = pos + 1 < buffer.length && buffer[pos + 1] == ' '
            val atEnd = pos + 1 >= buffer.length
            if (afterSpace || atEnd) {
                val nextUpper = afterSpace && pos + 2 < buffer.length &&
                        buffer[pos + 2].isUpperCase()
                if (nextUpper) return false
            }
        }

        return true
    }
}

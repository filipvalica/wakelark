package app.wakelark.tts

import app.wakelark.util.AppLogger

/**
 * Lightweight converter that transforms Markdown/SpeechMarkdown source text
 * into TTS-friendly plain text for natural spoken output.
 *
 * Supported conversions:
 *   **bold**       → "bold emphasis"
 *   # Header       → "heading: [text]"
 *   | col | table  → "two column table: [headers]" or "multi-column table"
 *   `code`         → "code: [snippet]"
 *   ```code block``` → "code block: [snippet]"
 *
 * All methods are pure functions — thread-safe and side-effect free.
 */
object SpeechMarkdownConverter {

    private const val TAG = "SpeechMarkdownConverter"

    private val FENCE = Regex("```[\\s\\S]*?```")
    private val FENCE_END = Regex("```$")
    private val INLINE_CODE = Regex("`([^`]+)`")
    private val BOLD = Regex("\\*\\*([^*]+)\\*\\*")
    private val ITALIC_STAR = Regex("\\*([^*]+)\\*")
    private val ITALIC_UNDERSCORE = Regex("(?<!_)_(?!_)(.+?)_(?<!_)")
    private val HEADING = Regex("(?m)^\\s*(#{1,6})\\s+(.+)$")
    private val LIST_ITEM = Regex("(?m)^\\s*[-*+]\\s+")
    private val LINK = Regex("\\[([^]]+)]\\([^)]+\\)")
    private val IMAGE = Regex("!\\[([^]]*)]\\([^)]+\\)")
    private val WORD_DASH = Regex("(?<=\\b\\w)-(?=\\w\\b)")
    private val HORIZONTAL_RULE = Regex("(?m)^\\s*[-*_]{3,}\\s*$")
    private val SPACES = Regex("\\s+")
    private val TABLE_DIVIDER = Regex("^\\|?\\s*(:?-{3,}:?\\s*\\|)+\\s*$")
    private val CELL_SPLIT = Regex("\\s*\\|\\s*")
    private val NEWLINES = Regex("\n+")

    /**
     * Convert Markdown/SpeechMarkdown source text to TTS-friendly spoken text.
     *
     * Returns empty string for null, empty, or blank input.
     *
     * @param input Raw markdown string (may contain mixed formatting)
     * @return TTS-friendly plain text
     */
    fun convert(input: String?): String {
        if (input.isNullOrBlank()) {
            return ""
        }

        try {
            var text = input

            // Step 1: Fenced code blocks (```...```) — replace before inline code
            text = text.replace(FENCE) { match ->
                val content = match.value
                    .removePrefix("```")
                    .replace(FENCE_END, "")
                    .trim()
                val normalized = normalizePunctuation(content)
                " code block: $normalized "
            }

            // Step 2: Inline code (`code`)
            text = text.replace(INLINE_CODE) { match ->
                val content = normalizePunctuation(match.groupValues[1])
                " code: $content "
            }

            // Step 3: Bold (**text**)
            text = text.replace(BOLD) { match ->
                val content = match.groupValues[1].trim()
                "$content emphasis"
            }

            // Step 4: Italic (*text* or _text_) — soften but don't remove
            text = text.replace(ITALIC_STAR) { match ->
                match.groupValues[1].trim()
            }
            text = text.replace(ITALIC_UNDERSCORE) { match ->
                match.groupValues[1].trim()
            }

            // Step 5: Headings (# ## ### etc.)
            text = text.replace(HEADING) { match ->
                val headingText = match.groupValues[2].trim()
                "heading: $headingText"
            }

            // Step 6: Table rows
            text = convertTables(text)

            // Step 7: Remove remaining markdown structure
            text = text.replace(LIST_ITEM, "")       // list items
            text = text.replace(LINK) { match ->
                // Links: [label](url) → label
                match.groupValues[1].trim()
            }
            text = text.replace(IMAGE) { match ->
                // Images: ![alt](url) → alt or empty
                match.groupValues[1].trim()
            }

            // Step 8: Remove markdown punctuation that would sound odd
            text = text.replace(">", " greater than ")
            text = text.replace("<", " less than ")
            text = text.replace("|", " ")
            text = text.replace("*", " ")
            text = text.replace("_", " ")
            text = text.replace("~", " ")
            text = text.replace("`", " ")

            // Step 9: Clean up dashes in words vs sentence-level
            text = text.replace(WORD_DASH, " ")  // word-joins → space
            text = text.replace(HORIZONTAL_RULE, " ") // horizontal rules

            // Step 10: Final whitespace collapse
            text = text.replace(SPACES, " ").trim()

            AppLogger.d(TAG, "SpeechMarkdown conversion: ${input.take(40)}... → ${text.take(40)}...")
            return text

        } catch (e: Exception) {
            AppLogger.e(TAG, "SpeechMarkdown conversion failed, returning raw text", e)
            return input
        }
    }

    /**
     * Normalize punctuation inside code snippets so they read naturally.
     * E.g., "use `x == 1`" → "code: x equals 1"
     */
    private fun normalizePunctuation(text: String): String {
        return text
            .replace("===", " equals ")
            .replace("==", " equals ")
            .replace("!==", " not equals ")
            .replace("!=", " not equals ")
            .replace("=>", " arrow ")
            .replace("->", " arrow ")
            .replace(">=", " greater or equal ")
            .replace("<=", " less or equal ")
            .replace("&&", " and ")
            .replace("||", " or ")
            .replace("+", " plus ")
            .replace("-", " minus ")
            .replace("*", " times ")
            .replace("/", " divided by ")
            .replace("%", " percent ")
            .replace("(", " ")
            .replace(")", " ")
            .replace("[", " ")
            .replace("]", " ")
            .replace("{", " ")
            .replace("}", " ")
            .replace(":", " colon ")
            .replace(";", " ")
            .replace(".", " ")
            .replace(",", " ")
            .replace("=", " equals ")
            .replace(SPACES, " ")
            .trim()
    }

    /**
     * Detect and convert markdown table rows to spoken descriptions.
     * - Header row (first |row|) → "N column table: col1 col2 ..."
     * - Divider row (|---|) → removed
     * - Data rows → converted to spoken row descriptions
     */
    private fun convertTables(text: String): String {
        val lines = text.split("\n")
        val result = StringBuilder()
        var columnCount = 0

        for (line in lines) {
            val trimmed = line.trim()
            val isTableRow = trimmed.startsWith("|") && trimmed.endsWith("|")
            val isTableDivider = trimmed.matches(TABLE_DIVIDER)

            if (isTableRow) {
                if (isTableDivider) {
                    // Skip divider row
                    continue
                }

                // Extract cells
                val cells = trimmed
                    .removePrefix("|")
                    .removeSuffix("|")
                    .split(CELL_SPLIT)
                    .map { it.trim() }
                    .filter { it.isNotBlank() }

                if (cells.isNotEmpty()) {
                    if (columnCount == 0) {
                        // First data row (header)
                        columnCount = cells.size
                        val colWord = if (columnCount == 2) "two column table"
                                      else if (columnCount == 3) "three column table"
                                      else "$columnCount column table"
                        result.append("$colWord: ${cells.joinToString(" ")}. ")
                    } else {
                        // Subsequent rows
                        result.append("${cells.joinToString(" ")}. ")
                    }
                }
            } else {
                columnCount = 0
                result.append(line).append("\n")
            }
        }

        return result.toString().replace(NEWLINES, "\n").trim()
    }
}

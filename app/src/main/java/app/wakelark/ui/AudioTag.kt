package app.wakelark.ui

/** `[[audio: <path>]]` in a reply: pure, so the stripping and the title have tests. */
object AudioTag {
    val TAG = Regex("\\[\\[\\s*audio:\\s*([^\\]]+?)\\s*\\]\\]", RegexOption.IGNORE_CASE)

    fun paths(text: String): List<String> = TAG.findAll(text).map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.distinct().toList()

    fun strip(text: String): String = text.replace(TAG, "").replace(Regex("\n{3,}"), "\n\n").trim()

    /** "future-ai-usa-prep-podcast.mp3" -> "Future ai usa prep podcast". */
    fun title(path: String): String = path.substringAfterLast('/').substringBeforeLast('.').replace(Regex("[-_]+"), " ").trim()
        .replaceFirstChar { it.uppercase() }.ifEmpty { "Audio" }

    /** "12:05" or "1:02:05". */
    fun clock(ms: Int): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}

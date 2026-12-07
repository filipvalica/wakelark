package app.wakelark.stt

/**
 * The user's own word list, edited in Settings: names the recognizer keeps getting wrong.
 * One entry per line:
 *   Birchhollow                  a word to listen for (sent to the recognizer as a hint)
 *   Bear Hollow = Birchhollow    what it heard = what was meant (fixed on the phone)
 * A hint alone did not stop place names being misheard, and the server-side correction
 * list cannot be edited from the phone, so the fix is applied here before anything else
 * reads the words: commands, text replies and the assistant all see the corrected text.
 *
 * A coined one-word name is also fixed when the recognizer splits it in two, without a second
 * line: 2026-10-29 16:45 the list had the misheard form, and "Birchhollow" still came through as
 * "birch hollow". See [splitForms] for which words get that and the trade-off.
 */
class WordFixes(private val pairs: List<Pair<Regex, String>>, val hints: List<String>) {

    /**
     * One pass over the text, so a replacement is never rescanned: "birch hollow = Birch Hollow
     * Park" must not have its own output rewritten by the split-name rule. At each spot the first
     * entry in the list wins, which is the longest and, among equals, the one the user wrote.
     */
    private val combined: Regex? = if (pairs.isEmpty()) null
        else Regex(pairs.joinToString("|") { "(${it.first.pattern})" }, RegexOption.IGNORE_CASE)

    fun apply(text: String): String {
        val all = combined ?: return text
        return all.replace(text) { m ->
            val i = (1..pairs.size).first { m.groups[it] != null }
            pairs[i - 1].second
        }
    }

    companion object {
        val EMPTY = WordFixes(emptyList(), emptyList())

        /**
         * The two-word spellings a name can be heard as: "Birchhollow" -> "birch hollow". Only for a
         * single capitalised word of letters (a name, not a plain word), split where both halves
         * keep at least four letters, so "Barnsall" does not turn the ordinary "barns all" into a
         * place. Halves that are real words ("Greenway" -> "green way") will still be rewritten
         * where the name is meant; the user chose to list the name.
         */
        fun splitForms(meant: String): List<String> {
            if (!Regex("[A-Z][a-z]{7,}").matches(meant)) return emptyList()
            return (4..meant.length - 4).map { "${meant.substring(0, it)} ${meant.substring(it)}" }
        }

        private fun heardPattern(heard: String): Regex {
            val words = heard.trim().split(Regex("\\s+")).joinToString("\\s+") { Regex.escape(it) }
            return Regex("(?<![\\w'])$words(?![\\w'])", RegexOption.IGNORE_CASE)
        }

        fun parse(list: String): WordFixes {
            val pairs = mutableListOf<Pair<Regex, String>>()
            val hints = mutableListOf<String>()
            val names = mutableListOf<String>()
            for (line in list.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }) {
                val parts = line.split(Regex("\\s*(?:=|->|→)\\s*"), limit = 2)
                if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                    // Longest first, so "Bear Hollow Road" is fixed before "Bear Hollow".
                    pairs += heardPattern(parts[0]) to parts[1].trim()
                    hints += parts[1].trim()
                    names += parts[1].trim()
                } else {
                    hints += line
                    names += line
                }
            }
            // Added after the user's own lines; the stable sort below keeps them behind an equal
            // pattern, so a derived split never overrides what the user wrote.
            for (name in names.distinct()) for (form in splitForms(name)) pairs += heardPattern(form) to name
            pairs.sortByDescending { it.first.pattern.length }
            return WordFixes(pairs, hints.distinct())
        }
    }
}

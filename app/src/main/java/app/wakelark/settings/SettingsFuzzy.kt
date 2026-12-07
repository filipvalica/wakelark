package app.wakelark.settings

import kotlin.math.max
import kotlin.math.min

/**
 * Setting names by close spelling. The recognizer hears "Hue style preferences" for "Cue style";
 * [SettingsSearch.find] wants every word to start a word of the title, so it finds
 * nothing. This runs only after that exact search found nothing: whole words first, then edit
 * distance with a cheaper swap between letters that sound alike at the start of a word.
 * "settings" and "preferences" are ignored. The best row above [MIN] wins; rows within [CLOSE] of
 * it come too, so the phone asks "Did you mean A or B?" only when two are close.
 *
 * Pure, no Android. Mirrors `phonestate.fuzzy_settings` in the server so both paths agree.
 */
object SettingsFuzzy {
    const val MIN = 0.78
    const val CLOSE = 0.08

    private val IGNORE = setOf(
        "setting", "settings", "preference", "preferences", "option", "options", "page", "screen", "pages", "take", "open", "show",
        "go", "bring", "pull", "up", "jump", "please", "called", "named", "about", "tell", "read", "change", "set",
        "the", "a", "an", "my", "me", "of", "for", "to", "on", "in", "it", "that", "this", "is", "are", "what", "whats", "how",
    )
    internal val HOMOPHONES = mapOf("queue" to "cue", "kew" to "cue")
    private val SOUND_ALIKE = listOf("ckqh", "bp", "dt", "fv", "gj", "mn", "sz")

    private fun alike(a: Char, b: Char) = SOUND_ALIKE.any { a in it && b in it }

    /** Damerau-Levenshtein (swapping two neighbours costs 1) with a 0.4 cost for sound-alike first letters. */
    fun editDistance(a: String, b: String): Double {
        val d = Array(a.length + 1) { DoubleArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i.toDouble()
        for (j in 0..b.length) d[0][j] = j.toDouble()
        for (i in 1..a.length) for (j in 1..b.length) {
            val sub = if (a[i - 1] == b[j - 1]) 0.0 else if (i == 1 && j == 1 && alike(a[0], b[0])) 0.4 else 1.0
            d[i][j] = min(min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + sub)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d[i][j] = min(d[i][j], d[i - 2][j - 2] + 1)
        }
        return d[a.length][b.length]
    }

    /** 0 to 1: 1 for the same word, high for one stem inside the other, else 1 - distance / length. */
    fun wordSimilarity(a: String, b: String): Double = when {
        a == b -> 1.0
        a.length >= 4 && b.length >= 4 && (a.startsWith(b) || b.startsWith(a)) -> 0.92
        min(a.length, b.length) < 3 -> 0.0
        else -> max(0.0, 1.0 - editDistance(a, b) / max(a.length, b.length))
    }

    private fun nameScore(name: List<String>, query: List<String>): Double {
        if (name.isEmpty() || query.isEmpty()) return 0.0
        val sims = name.map { n -> query.maxOf { wordSimilarity(n, it) } }
        if (sims.min() < 0.5) return 0.0
        val used = query.count { q -> name.maxOf { wordSimilarity(it, q) } >= 0.7 }
        return sims.average() * used / query.size
    }

    private fun tokens(s: String) = SettingsSearch.words(s).filter { it !in IGNORE }

    /** The query as meaningful words (homophones folded), or empty when there is nothing to match. */
    fun query(phrase: String): List<String> = tokens(phrase).map { HOMOPHONES[it] ?: it }.takeIf { it.size in 1..5 } ?: emptyList()

    /** Rows whose title (or a synonym) is a close spelling of [phrase], best first; only close runners-up. */
    fun find(items: List<SettingsSearch.Item>, phrase: String, limit: Int = 3): List<SettingsSearch.Item> {
        val q = query(phrase)
        if (q.isEmpty()) return emptyList()
        val scored = items.mapIndexedNotNull { i, item ->
            val label = tokens(item.label)
            var best = (listOf(label) + item.synonyms.map { tokens(it) }).maxOf { nameScore(it, q) }
            if (label.size == 1 && q.size == 1 && q[0].length < 5 && best < 1.0) best *= 0.95
            if (best >= MIN) Triple(best, i, item) else null
        }.sortedWith(compareBy({ -it.first }, { it.second }))
        if (scored.isEmpty()) return emptyList()
        val top = scored[0].first
        return scored.take(limit).filter { top - it.first <= CLOSE }.map { it.third }
    }
}

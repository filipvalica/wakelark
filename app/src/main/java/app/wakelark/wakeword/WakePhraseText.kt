package app.wakelark.wakeword

/** Matching spoken text against the wake phrase. Pure. */
object WakePhraseText {
    private fun norm(s: String) = s.lowercase().replace('’', '\'').replace(Regex("[^\\p{L}' ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** [text] says the phrase ("Say hey, Isaac." contains "hey isaac"). */
    fun contains(text: String, phrase: String): Boolean {
        val p = norm(phrase)
        if (p.isEmpty()) return false
        return " ${norm(text)} ".contains(" $p ")
    }

    /**
     * [text] holds words the "HEY AS IT" wake spelling (v62) fires on when a speaker says them: every look-alike
     * sentence that woke it in temp/kws/asit_bench.py matches, and 15 of 1259 real replies do (2026-11-17).
     */
    fun soundsLikeWake(text: String) = LOOKALIKE.containsMatchIn(norm(text))
    private val LOOKALIKE = Regex("\\bh?as (it|if)\\b|\\b(hey|hay) is it\\b")

    /**
     * What follows the wake phrase when [text] starts with it (exactly or as a near mishearing), "" when the phrase is all
     * there is, null when [text] does not start with it.
     */
    fun afterPhrase(text: String, phrase: String): String? {
        val n = consumed(text, phrase) ?: return null
        return norm(text).split(' ').drop(n).joinToString(" ")
    }

    /** How many words of [text] the phrase takes up, or null when it does not start with it. */
    private fun consumed(text: String, phrase: String): Int? {
        val words = norm(text).split(' ').filter { it.isNotEmpty() }
        val pw = norm(phrase).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty() || pw.size < 2) return null
        if (words.size >= pw.size && words.take(pw.size) == pw) return pw.size
        // The greeting may be misheard as another greeting word; the name may be split or off by a letter ("isaak", "i sack").
        if (words.first() !in HEY_WORDS) return null
        val name = pw.drop(1).joinToString("")
        val tol = (name.length / 4).coerceAtLeast(1)
        for (k in 1..pw.size) {  // name spread over k words
            if (words.size < 1 + k) continue
            val cand = words.subList(1, 1 + k).joinToString("")
            if (distance(cand, name) <= tol) return 1 + k
        }
        return null
    }

    private val HEY_WORDS = setOf("hey", "hay", "hi", "a", "ay")

    private fun distance(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) {
                val tmp = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return d[b.length]
    }
}

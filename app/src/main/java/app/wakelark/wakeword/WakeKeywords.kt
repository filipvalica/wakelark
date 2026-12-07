package app.wakelark.wakeword

/**
 * Keyword lines for "hey <name>" when the assistant has a name of the user's choosing
 * (2026-10-28 17:10: the name the user picks also wakes the app). Pure, so the spellings
 * can be pinned by a test against the bench.
 *
 * The keyword model spots token strings, not text. Its tokens come from a sentencepiece
 * unigram model; tokenizing a word the way the model was trained needs the piece scores
 * (assets/kws/bpe.vocab, exported from the model's bpe.model), not only the piece list:
 * a Viterbi search over those scores matched sentencepiece on 5000 of 5000 dictionary
 * words, picking pieces by rank alone on 203 (temp/wf39/name-bench/export_vocab.py).
 * The bundled sherpa-onnx can also tokenize plain-text keywords itself (modelingUnit +
 * bpeVocab), but the bench's Python build has no such option, so that path could not be
 * benched, and it would re-spell the hand-made "hey isaac" lines.
 *
 * Several spellings per name, as keywords.txt spells ISAAC sixteen ways: the decoder drops
 * a phrase whose exact tokens fall out of its search, and a second spelling of the same
 * sounds catches some of those (one spelling 99/166, sixteen 117/166 in the 2026-10-26
 * bench). [variants] makes them by rule: unstressed endings (-er/-a, -y/-ee), consonant
 * spellings (c/k/s, x/ks, ph/f, doubled letters), "hey" run into the name, and a split
 * after the first vowel. Bench: temp/wf39/name-bench/bench.py.
 */
class WakeKeywords(scores: Map<String, Float>) {

    companion object {
        /** Keyword tag of a generated wake phrase; keywords.txt uses hey_isaac. */
        const val TAG = "wake"
        const val MAX_LINES = 12
        private const val BASE_PHRASES = 3
        private const val WORD_START = "▁"
        private val HEY = listOf("HEY", "HAY", "HI")

        /** bpe.vocab lines ("piece<TAB>score"); the first three are blank, sos/eos and unk. */
        fun parse(lines: List<String>): WakeKeywords = WakeKeywords(
            lines.drop(3).mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { (p, s) -> s.toFloatOrNull()?.let { p to it } } }.toMap()
        )

        /** Spellings of one upper-case word, the word itself first. */
        fun variants(w: String): List<String> {
            val out = mutableListOf(w)
            fun add(v: String) { if (v.isNotEmpty() && v != w && v !in out && v.all { it in 'A'..'Z' || it == '\'' }) out.add(v) }
            // Endings: how the model may hear an unstressed last syllable. First match only.
            val endings = listOf(
                "ER" to listOf("A", "UR"), "AR" to listOf("A", "ER"), "OR" to listOf("A", "ER"), "A" to listOf("AH", "ER"),
                "IE" to listOf("EE", "Y"), "EY" to listOf("EE", "Y"), "Y" to listOf("EE", "IE"), "I" to listOf("EE", "Y"),
                "O" to listOf("OH", "OW"), "C" to listOf("K", "CK"), "X" to listOf("KS", "CKS"),
            )
            endings.firstOrNull { (a, _) -> w.endsWith(a) && w.length > a.length + 1 }?.let { (a, bs) ->
                bs.forEach { b -> add(w.dropLast(a.length) + b) }
            }
            // Consonant spellings of the same sounds.
            add(w.replace("PH", "F"))
            add(w.replace("CK", "K"))
            add(w.replace(Regex("C(?=[EIY])"), "S"))
            add(w.replace(Regex("C(?![EIYKH])"), "K"))
            add(w.replace("QU", "KW"))
            add(w.replace("X", "KS"))
            add(w.replace(Regex("([A-Z])\\1"), "$1"))
            add(w.replace(Regex("(?<=[AEIOU])S(?=[AEIOU])"), "Z"))
            // A silent final e.
            if (w.length > 3 && Regex("[^AEIOU]E$").containsMatchIn(w)) add(w.dropLast(1))
            // Two words after the first vowel group, the way "I SAC" spells ISAAC.
            Regex("^([^AEIOUY]*[AEIOUY]+)([^AEIOUY].*[AEIOUY].*)$").find(w)?.let { out.add(it.groupValues[1] + " " + it.groupValues[2]) }
            return out
        }

        /** Upper-case words of a name, apostrophes kept; null if it has a letter outside A-Z. */
        fun words(name: String): List<String>? {
            val ws = name.uppercase().replace('’', '\'').split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
            return ws.takeIf { it.isNotEmpty() && it.all { w -> w.all { c -> c in 'A'..'Z' || c == '\'' } } }
        }
    }

    private val scores = scores
    private val maxPiece = scores.keys.maxOfOrNull { it.length } ?: 1

    /** Sentencepiece pieces for one upper-case word (a leading word-start mark), or null. */
    fun encode(word: String): List<String>? {
        val t = WORD_START + word
        val n = t.length
        val best = arrayOfNulls<Double>(n + 1)
        val back = IntArray(n + 1)
        best[0] = 0.0
        for (e in 1..n) {
            for (b in maxOf(0, e - maxPiece) until e) {
                val base = best[b] ?: continue
                val s = scores[t.substring(b, e)] ?: continue
                val v = base + s
                val cur = best[e]
                if (cur == null || v > cur) { best[e] = v; back[e] = b }
            }
        }
        if (best[n] == null) return null
        val out = ArrayList<String>()
        var e = n
        while (e > 0) { val b = back[e]; out.add(t.substring(b, e)); e = b }
        return out.reversed()
    }

    /**
     * Sherpa stream keywords for "hey <name>" ("tokens @wake" lines joined by "/"), at most
     * [MAX_LINES], or null when the name cannot be spelled in the model's tokens (a letter
     * outside A-Z): the app then uses the Google recognizer for the wake phrase.
     */
    fun forName(name: String): String? {
        val ws = words(name) ?: return null
        val phrases = mutableListOf<String>()
        fun put(hey: String, parts: List<String>, joined: Boolean = false) {
            phrases.add(if (joined) hey + parts.first() + (if (parts.size > 1) " " + parts.drop(1).joinToString(" ") else "")
                        else hey + " " + parts.joinToString(" "))
        }
        put(HEY[0], ws); put(HEY[1], ws); put(HEY[0], ws, joined = true)
        fun putVariants(hey: String) = ws.forEachIndexed { i, w -> variants(w).drop(1).forEach { v -> put(hey, ws.toMutableList().also { it[i] = v }) } }
        putVariants(HEY[0])
        put(HEY[2], ws)
        putVariants(HEY[1])
        val lines = LinkedHashSet<String>()
        for ((i, p) in phrases.withIndex()) {
            // Only the three plain spellings must encode; a variant that cannot is dropped, not the whole name.
            val enc = p.split(' ').map { encode(it) }
            if (enc.any { it == null }) { if (i < BASE_PHRASES) return null else continue }
            val toks = enc.flatMap { it!! }
            lines.add(toks.joinToString(" "))
            if (lines.size == MAX_LINES) break
        }
        return lines.joinToString("/") { "$it @$TAG" }
    }
}

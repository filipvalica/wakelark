package app.wakelark.play

/** An installed app as the matcher sees it: the label on the launcher and the package. */
data class AppEntry(val label: String, val pkg: String)

/**
 * Matches what was said ("spotify", "the maps app", "pocket casts", "calc") against the labels
 * of installed apps. Pure, so the near misses are table-tested.
 *
 * Tiers, best first: the same words; the spoken words are a run of words inside the label
 * ("maps" in "Google Maps"), or the label inside the spoken words; every spoken word starts a
 * label word ("calc" for "Calculator", at least three letters); one slip in the spelling
 * ("spotifi"). The best tier decides: one app opens, two are asked about, more than two ask
 * about the two with the shortest labels.
 */
object AppMatcher {
    sealed interface Result {
        data class One(val app: AppEntry) : Result
        data class Close(val a: AppEntry, val b: AppEntry) : Result
        object None : Result
    }

    private val FILLER = setOf("the", "my", "app", "application", "a", "an", "please")

    private val NON_WORD = Regex("[^\\p{L}\\p{N} ]")

    fun words(s: String): List<String> = s.lowercase().replace('’', '\'').replace("'s", "s").replace("&", " and ")
        .replace(NON_WORD, " ").split(' ').filter { it.isNotEmpty() && it !in FILLER }

    /**
     * [strict] is for "open <name>", where a wrong guess opens the wrong app instead of reaching the
     * assistant: the name must be the whole label, a run of label words that is a full word of at
     * least four letters (or several words), a prefix or one slip. A label merely found inside a
     * longer sentence ("open the phone number from the email" -> Phone) never counts.
     */
    fun match(spoken: String, apps: List<AppEntry>, strict: Boolean = false): Result {
        val said = words(spoken)
        if (said.isEmpty()) return Result.None
        val scored = apps.distinctBy { it.label.lowercase() }.mapNotNull { app ->
            val tier = tier(said, words(app.label)) ?: return@mapNotNull null
            if (strict && !wellMatched(tier, said)) return@mapNotNull null
            tier to app
        }
        if (scored.isEmpty()) return Result.None
        val best = scored.minOf { it.first }
        val top = scored.filter { it.first == best }.map { it.second }.sortedBy { it.label.length }
        return when {
            top.size == 1 -> Result.One(top[0])
            else -> Result.Close(top[0], top[1])
        }
    }

    /**
     * Up to two labels worth offering after [match] found nothing ("I couldn't find X. Did you mean
     * Y or Z?"). The loose tiers first (a label that contains the words or the other way round, a
     * prefix, one slip), then labels a few letters off, nearest first. Nothing very different is offered.
     */
    fun suggest(spoken: String, apps: List<AppEntry>): List<AppEntry> {
        val said = words(spoken)
        if (said.isEmpty()) return emptyList()
        val distinct = apps.distinctBy { it.label.lowercase() }
        val labels = distinct.map { it to words(it.label) }
        val loose = labels.mapNotNull { (app, label) -> tier(said, label)?.let { it to app } }
        if (loose.isNotEmpty()) {
            return loose.sortedWith(compareBy({ it.first }, { it.second.label.length })).take(2).map { it.second }
        }
        val a = said.joinToString("")
        if (a.length < 4) return emptyList()
        return labels.mapNotNull { (app, label) ->
            val b = label.joinToString("")
            if (b.length < 4) return@mapNotNull null
            val d = editDistance(a, b)
            if (d <= maxOf(2, minOf(a.length, b.length) / 3)) d to app else null
        }.sortedWith(compareBy({ it.first }, { it.second.label.length })).take(2).map { it.second }
    }

    internal fun wellMatched(tier: Double, said: List<String>): Boolean = when {
        tier == 1.0 -> true
        tier == 2.0 -> said.size > 1 || said[0].length >= 4
        tier > 2.0 && tier < 4.0 -> false
        else -> true
    }

    private fun tier(said: List<String>, label: List<String>): Double? {
        if (label.isEmpty()) return null
        if (said == label || said.joinToString("") == label.joinToString("")) return 1.0
        if (containsRun(label, said)) return 2.0
        // The label inside what was said ("open the google maps app"): the longer label is the better fit.
        if (containsRun(said, label)) return 3.0 - 0.1 * label.size
        if (said.all { w -> w.length >= 3 && label.any { it.startsWith(w) } }) return 4.0
        val a = said.joinToString(""); val b = label.joinToString("")
        if (a.length >= 5 && b.length >= 5 && editDistance(a, b) <= (if (a.length >= 9) 2 else 1)) return 5.0
        return null
    }

    private fun containsRun(whole: List<String>, part: List<String>): Boolean {
        if (part.isEmpty() || part.size > whole.size) return false
        return (0..whole.size - part.size).any { i -> whole.subList(i, i + part.size) == part }
    }

    private fun editDistance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }
}

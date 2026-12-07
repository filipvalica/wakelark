package app.wakelark.settings

/**
 * Finds a setting from words: the search box at the top of Settings, and "open <setting>
 * settings" by voice. Pure (no Android): the catalog ([SettingsCatalog]) turns its rows into
 * [Item]s and this ranks them.
 *
 * A word of the query must start a word of the row's title, a synonym or its description (so
 * "alarm" finds "alarms"); every word of the query must match somewhere. A title match counts
 * most, then a synonym, then the description.
 */
object SettingsSearch {
    data class Item(
        val key: String,
        val label: String,
        val description: String = "",
        val synonyms: List<String> = emptyList(),
    )

    data class Hit(val item: Item, val score: Int)

    private const val IN_LABEL = 8
    private const val IN_SYNONYM = 5
    private const val IN_DESCRIPTION = 2
    private const val EXACT_BONUS = 20

    /** Words that carry no meaning in a request for a setting. */
    private val FILLER = setOf(
        "the", "a", "an", "my", "me", "setting", "settings", "option", "options", "page", "screen", "for", "of", "to", "on", "in",
        "called", "named", "please", "that", "this", "it",
    )

    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

    fun words(s: String): List<String> =
        s.lowercase().replace('’', '\'').replace(NON_WORD, " ").trim().split(' ').filter { it.isNotEmpty() }

    /** "alarms" and "alarm" meet in the middle. */
    private fun stem(w: String) = if (w.length > 3 && w.endsWith("s")) w.dropLast(1) else w

    private fun starts(textWords: List<String>, q: String): Boolean = textWords.any { stem(it).startsWith(stem(q)) }

    private fun score(item: Item, queryWords: List<String>): Int {
        if (queryWords.isEmpty()) return 0
        val label = words(item.label)
        val syn = item.synonyms.flatMap { words(it) }
        val desc = words(item.description)
        var total = 0
        for (q in queryWords) {
            total += when {
                starts(label, q) -> IN_LABEL
                starts(syn, q) -> IN_SYNONYM
                starts(desc, q) -> IN_DESCRIPTION
                else -> return 0
            }
        }
        if (label == queryWords) total += EXACT_BONUS
        return total
    }

    /** Rows matching every word of [query], best first; empty for a blank query. */
    fun search(items: List<Item>, query: String, limit: Int = 12): List<Hit> {
        val q = words(query)
        if (q.isEmpty()) return emptyList()
        return items.map { Hit(it, score(it, q)) }.filter { it.score > 0 }
            .sortedWith(compareByDescending<Hit> { it.score }.thenBy { it.item.label.lowercase() }).take(limit)
    }

    /** What a spoken request resolves to. */
    sealed class Match {
        data class One(val item: Item) : Match()
        data class Several(val items: List<Item>) : Match()
        object None : Match()
    }

    /**
     * The one setting a spoken phrase names. Filler words ("the", "settings") are dropped; the
     * best row wins when it clearly leads, a tie is [Match.Several] so the phone can ask.
     */
    fun find(items: List<Item>, phrase: String): Match {
        val q = words(phrase).filter { it !in FILLER }
        if (q.isEmpty()) return Match.None
        val hits = items.map { Hit(it, score(it, q)) }.filter { it.score > 0 }.sortedByDescending { it.score }
        if (hits.isEmpty()) return Match.None
        val top = hits[0].score
        val leaders = hits.filter { it.score == top }
        return if (leaders.size == 1) Match.One(leaders[0].item) else Match.Several(leaders.take(3).map { it.item })
    }
}

/**
 * "Open <setting> settings" / "take me to the <setting> setting" / the assistant's
 * `[[do: open setting <label>]]`. [explicit] is true for the forms that can only mean a
 * setting ("open setting X"), so a miss is answered instead of being passed on to the assistant.
 */
data class SettingsOpenCommand(val phrase: String, val explicit: Boolean) {
    companion object {
        private val LEAD = Regex("^(?:(?:hey )?isaac )?(?:(?:ok|okay|so|hey) )*(?:(?:can|could|would|will) you |please )*", RegexOption.IGNORE_CASE)
        private val VERBS = "(?:open|show me|show|take me to|bring up|pull up|go to|jump to|navigate to|navigating to|taking you to)"
        // "Take me to the settings speech speed" (QA v0.82) counts as well as "the setting"; "the settings page" stays the screen.
        private val EXPLICIT = Regex("^$VERBS (?:the |my )?(?:setting|settings(?! (?:page|screen|menu)$)|option|preference) (?:for |called |named |about )?(.+)$", RegexOption.IGNORE_CASE)
        private val TRAILING = Regex("^$VERBS (?:the |my )?(.+?) (?:settings?|options?|preferences?|page|screen)$", RegexOption.IGNORE_CASE)
        private val WHERE_I_CAN = Regex("^where (?:i|you) can (?:set|change|choose|pick|select) (?:the |my )?", RegexOption.IGNORE_CASE)
        private val AND_SETTINGS = Regex(" and$", RegexOption.IGNORE_CASE)
        private val VAGUE = setOf("it", "that", "this", "them", "app", "phone", "android", "system", "wifi", "bluetooth", "my", "the", "all", "your", "wakelark", "isaac")

        fun parse(utterance: String): SettingsOpenCommand? {
            val said = utterance.replace('’', '\'').replace(Regex("[^\\p{L}\\p{N}' &\\-]"), " ").replace(Regex("\\s+"), " ").trim()
                .replace(LEAD, "").replace(Regex(" (?:please|for me|now|thanks)$", RegexOption.IGNORE_CASE), "").trim()
            EXPLICIT.matchEntire(said)?.let { m -> return of(m.groupValues[1], explicit = true) }
            TRAILING.matchEntire(said)?.let { m -> return of(m.groupValues[1], explicit = false) }
            return null
        }

        private fun of(raw: String, explicit: Boolean): SettingsOpenCommand? {
            // "navigating to where I can set the assistant name and preferences": the setting is the name in the middle.
            val phrase = raw.trim().replace(WHERE_I_CAN, "").replace(AND_SETTINGS, "").trim()
            val w = SettingsSearch.words(phrase)
            if (w.isEmpty() || w.size > 6 || w.all { it in VAGUE }) return null
            return SettingsOpenCommand(phrase, explicit)
        }

        fun notFound(phrase: String) = "I couldn't find a setting called $phrase."
        fun opening(label: String) = "Opening $label."
        private fun orList(l: List<String>) = l.dropLast(1).joinToString(", ") + (if (l.size > 1) " or " else "") + l.last()
        fun didYouMean(labels: List<String>) = "Did you mean ${orList(labels)}?"
        fun ask(labels: List<String>) = "Which one: ${orList(labels)}?"
    }
}

/** What the phone does with a [SettingsOpenCommand]; pure, so the three outcomes are tested. */
sealed class SettingsOpenReply {
    data class Open(val key: String, val label: String, val line: String) : SettingsOpenReply()
    data class Say(val line: String) : SettingsOpenReply()
    /** Not a setting after all (a spoken request that matched nothing): the words go on to the assistant. */
    object PassOn : SettingsOpenReply()

    companion object {
        /** Nothing matched exactly: a misheard name ("Hue style" for "Cue style") opens when one row is close, asks when two are. */
        private fun closeSpelling(items: List<SettingsSearch.Item>, cmd: SettingsOpenCommand, fromAssistant: Boolean): SettingsOpenReply {
            val close = SettingsFuzzy.find(items, cmd.phrase)
            return when {
                close.size == 1 -> Open(close[0].key, close[0].label, SettingsOpenCommand.opening(close[0].label))
                close.size > 1 -> Say(SettingsOpenCommand.didYouMean(close.map { it.label }))
                fromAssistant || cmd.explicit -> Say(SettingsOpenCommand.notFound(cmd.phrase))
                else -> PassOn
            }
        }

        fun of(items: List<SettingsSearch.Item>, cmd: SettingsOpenCommand, fromAssistant: Boolean): SettingsOpenReply =
            when (val m = SettingsSearch.find(items, cmd.phrase)) {
                is SettingsSearch.Match.One -> Open(m.item.key, m.item.label, SettingsOpenCommand.opening(m.item.label))
                is SettingsSearch.Match.Several -> Say(SettingsOpenCommand.ask(m.items.map { it.label }))
                SettingsSearch.Match.None -> closeSpelling(items, cmd, fromAssistant)
            }
    }
}

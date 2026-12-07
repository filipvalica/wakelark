package app.wakelark.testmark

/**
 * Reads what the bridge says while a phone test card runs ("v53: 17 steps. Step 1 of 17: ...",
 * "Marked pass. Step 2 of 17: ...", "v53 done: 15 pass, 1 fail, 1 skip.", "Stopped v53 at step 4 of 17.")
 * so the mark notification can show the current step. Pure, so it runs in JVM tests.
 *
 * A card is told apart from a recipe or repair guide by its title: a card file is named v<number>
 * (the bridge uses the file name as the title), a guide has a name.
 */
object CardReply {
    sealed class Event {
        data class Step(val title: String, val n: Int, val of: Int, val text: String) : Event()
        data class Finished(val title: String, val summary: String) : Event()
        data class Stopped(val title: String) : Event()
    }

    private const val TITLE = """v\d[\w .]{0,20}?"""
    private val START = Regex("""^($TITLE): \d+ steps?\..*?Step (\d+) of (\d+): (.+)$""", RegexOption.DOT_MATCHES_ALL)
    private val MARKED = Regex("""^Marked (?:pass|fail|skip)\. Step (\d+) of (\d+): (.+)$""", RegexOption.DOT_MATCHES_ALL)
    private val BARE = Regex("""^Step (\d+) of (\d+): (.+)$""", RegexOption.DOT_MATCHES_ALL)
    private val DONE = Regex("""^($TITLE) done: (.*)$""", RegexOption.DOT_MATCHES_ALL)
    private val STOPPED = Regex("""^Stopped ($TITLE) at step \d+ of \d+\.?$""")

    /** [activeTitle] is the card already known to run, or null. A bare "Step n of m" or "Marked ..." counts only for a known card. */
    fun parse(reply: String, activeTitle: String?): Event? {
        val t = reply.trim()
        START.find(t)?.let { return Event.Step(it.groupValues[1], it.groupValues[2].toInt(), it.groupValues[3].toInt(), it.groupValues[4].trim()) }
        DONE.find(t)?.let { return Event.Finished(it.groupValues[1], it.groupValues[2].trim()) }
        STOPPED.find(t)?.let { return Event.Stopped(it.groupValues[1]) }
        if (activeTitle == null) return null
        (MARKED.find(t) ?: BARE.find(t))?.let { return Event.Step(activeTitle, it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].trim()) }
        return null
    }
}

/** What the notification should do after a reply. */
sealed class MarkUi {
    data class Show(val title: String, val n: Int, val of: Int, val text: String) : MarkUi()
    data class Done(val title: String, val summary: String) : MarkUi()
    object Clear : MarkUi()
}

/** Which card is running, learned from the replies. One instance per process. */
class CardTracker {
    @Volatile var active: String? = null
        private set

    /** [fallbackTitle]: the card a tapped button belonged to, for a process that restarted since the card began. */
    fun onReply(reply: String, fallbackTitle: String? = null): MarkUi? = when (val e = CardReply.parse(reply, active ?: fallbackTitle)) {
        is CardReply.Event.Step -> { active = e.title; MarkUi.Show(e.title, e.n, e.of, e.text) }
        is CardReply.Event.Finished -> { active = null; MarkUi.Done(e.title, e.summary) }
        is CardReply.Event.Stopped -> { active = null; MarkUi.Clear }
        null -> null
    }
}

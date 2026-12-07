package app.wakelark.play

/** "Apps the assistant can open" as a list to tick: pure, so the order, the summary and what is kept are tested. */
object OpenAppsChoices {
    /** The installed apps by label, A to Z. */
    fun sorted(installed: List<AppEntry>): List<AppEntry> =
        installed.distinctBy { it.pkg }.sortedWith(compareBy({ it.label.lowercase() }, { it.pkg }))

    /** What the row shows: "None", the labels when there are up to three, else a count. Apps no longer installed are not counted. */
    fun summary(installed: List<AppEntry>, allowed: Set<String>): String {
        val on = sorted(installed).filter { it.pkg in allowed }
        return when {
            on.isEmpty() -> "None"
            on.size <= 3 -> on.joinToString(", ") { it.label }
            else -> "${on.size} apps"
        }
    }

    /**
     * What is saved after the dialog: the ticked apps, plus any earlier choice whose app is not
     * installed right now (removed or hidden for a while), so reinstalling it does not lose the choice.
     */
    fun saved(installed: List<AppEntry>, previous: Set<String>, ticked: Set<String>): Set<String> {
        val here = installed.map { it.pkg }.toSet()
        return ticked.filter { it in here }.toSet() + previous.filter { it !in here }
    }
}

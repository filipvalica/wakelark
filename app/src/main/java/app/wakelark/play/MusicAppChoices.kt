package app.wakelark.play

/** The "Music app" setting as a list: pure, so the order and the wording of the saved choice are tested. */
object MusicAppChoices {
    /** One row in the picker: [pkg] is empty for Automatic. */
    data class Choice(val pkg: String, val label: String)

    /** Automatic first, then the installed apps that can play music (known services first). */
    fun choices(installed: List<PlayApp>, automaticLabel: String): List<Choice> =
        listOf(Choice("", automaticLabel)) + PlayTargets.musicChoices(installed).map { Choice(it.pkg, it.name) }

    /** The index of the saved choice; Automatic when it is empty or that app is gone. */
    fun selected(choices: List<Choice>, saved: String): Int = choices.indexOfFirst { it.pkg == saved && saved.isNotEmpty() }.takeIf { it >= 0 } ?: 0

    /** What the row shows under its title. */
    fun summary(choices: List<Choice>, saved: String): String = choices[selected(choices, saved)].label
}

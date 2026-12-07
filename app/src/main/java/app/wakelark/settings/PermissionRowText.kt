package app.wakelark.settings

/**
 * The words on Settings' "Permissions & access" page, kept pure so they are tested. A row says
 * its state in a word and an icon, never in colour alone: "Allowed", or "Not allowed" with an
 * Allow button (2026-10-29: the old rows differed from a granted row by a few words on
 * identical buttons, and nobody could tell which needed attention).
 */
object PermissionRowText {
    const val ALLOWED = "Allowed"
    const val NOT_ALLOWED = "Not allowed"
    const val BUTTON_ALLOW = "Allow"
    /** Android will not show its dialog again: the button opens the app's own page instead. */
    const val BUTTON_OPEN_SETTINGS = "Open settings"
    const val BLOCKED_NOTE = "Android will not ask again. Allow it in the app's settings."

    /**
     * "N of M allowed" over the required rows only. An optional row (screen access, for people who
     * never ask for a screenshot) still shows its own state but does not make the page read
     * "incomplete". Each pair is (allowed, optional).
     */
    fun counts(rows: List<Pair<Boolean, Boolean>>): Pair<Int, Int> {
        val required = rows.filter { !it.second }
        return required.count { it.first } to required.size
    }

    fun state(allowed: Boolean) = if (allowed) ALLOWED else NOT_ALLOWED

    /** The status line at the top of the page and on the Settings list: "All allowed" or "3 of 4 allowed". */
    fun summary(allowed: Int, total: Int): String =
        if (total <= 0 || allowed >= total) "All allowed" else "$allowed of $total allowed"

    fun buttonLabel(allowed: Boolean, blocked: Boolean): String? = when {
        allowed -> null
        blocked -> BUTTON_OPEN_SETTINGS
        else -> BUTTON_ALLOW
    }

    /** What a screen reader says for the whole row, including what a tap does. */
    fun description(name: String, why: String, allowed: Boolean, blocked: Boolean): String =
        "$name. ${state(allowed)}. $why." + when {
            allowed -> " Tap to review in settings."
            blocked -> " $BLOCKED_NOTE Tap to open settings."
            else -> " Tap to allow."
        }
}

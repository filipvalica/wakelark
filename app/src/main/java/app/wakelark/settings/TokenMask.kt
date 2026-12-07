package app.wakelark.settings

/** What an accessibility service is told the API token field holds: its length as dots, never the value. */
object TokenMask {
    const val MAX_DOTS = 32

    fun forAccessibility(text: CharSequence?): String = "\u2022".repeat((text?.length ?: 0).coerceAtMost(MAX_DOTS))
}

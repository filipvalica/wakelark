package app.wakelark.settings

/**
 * "Theme": follow the phone, or light, or dark. Stored as the additive key `theme_mode`
 * ([stored]). Before v46 the theme was the boolean `key_dark_mode`, which defaulted to dark and
 * so overrode the phone. An install that saved that boolean keeps what it chose; one that never
 * did follows the phone. Choosing Light or Dark also writes the old boolean.
 */
enum class ThemeMode(val stored: String, val label: String) {
    SYSTEM("system", "Match phone"),
    LIGHT("light", "Light"),
    DARK("dark", "Dark");

    companion object {
        fun fromStored(stored: String?): ThemeMode? = entries.firstOrNull { it.stored == stored }

        /** [stored] if valid; else the old boolean when it was ever saved ([legacyDark] non-null); else follow the phone. */
        fun resolve(stored: String?, legacyDark: Boolean?): ThemeMode =
            fromStored(stored) ?: when (legacyDark) {
                true -> DARK
                false -> LIGHT
                null -> SYSTEM
            }

        /** AppCompatDelegate night-mode constants: NO 1, YES 2, FOLLOW_SYSTEM -1. */
        fun nightMode(mode: ThemeMode): Int = when (mode) {
            SYSTEM -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            LIGHT -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
            DARK -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
        }
    }
}

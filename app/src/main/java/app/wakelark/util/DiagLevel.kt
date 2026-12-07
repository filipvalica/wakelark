package app.wakelark.util

/**
 * The Diagnostics "Log detail" choice. Stored in the old `log_level` int so a saved value
 * carries over: 3 Verbose, 2 Normal, 1 or lower Errors only. Warnings and errors are kept at
 * every level; the choice only thins out info and debug lines (AppLogger).
 */
enum class DiagLevel(val level: Int, val label: String) {
    VERBOSE(AppLogger.DEBUG, "Verbose"),
    NORMAL(AppLogger.INFO, "Normal"),
    ERRORS_ONLY(AppLogger.WARN, "Errors only");

    /** Whether a line of [kind] is kept at this level. */
    fun keeps(kind: LogBuffer.Level): Boolean = when (kind) {
        LogBuffer.Level.ERROR, LogBuffer.Level.WARN -> true
        LogBuffer.Level.INFO -> level >= AppLogger.INFO
        LogBuffer.Level.DEBUG -> level >= AppLogger.DEBUG
    }

    companion object {
        /** A stored int, including the retired Error (0) and None (-1), as one of the three. */
        fun fromStored(stored: Int): DiagLevel = when {
            stored >= AppLogger.DEBUG -> VERBOSE
            stored == AppLogger.INFO -> NORMAL
            else -> ERRORS_ONLY
        }
    }
}

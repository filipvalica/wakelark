package app.wakelark.camera

/**
 * Watch mode remarks, a preference rather than a fixed default:
 * ASK sends nothing on its own, IMPORTANT is the old "quiet" style, CHANGES is the old "normal".
 * An explicit "watch quietly" said aloud beats ASK for that session.
 */
enum class WatchRemarks(val id: String, val word: String) {
    ASK("ask", "on request"), IMPORTANT("important", "quiet"), CHANGES("changes", "normal");

    companion object {
        /** [stored] is the saved id; with none saved, the old Quiet switch decides. */
        fun fromStored(stored: String?, legacyQuiet: Boolean): WatchRemarks =
            entries.firstOrNull { it.id == stored } ?: if (legacyQuiet) IMPORTANT else CHANGES

        /** False when watch mode must not send a gated frame: it speaks only when asked. */
        fun sendsFrames(r: WatchRemarks, quiet: Boolean) = !(r == ASK && !quiet)

        fun confirmation(r: WatchRemarks, quiet: Boolean): String = when {
            !sendsFrames(r, quiet) -> "Watching. I'll only speak when you ask."
            quiet -> "Watching quietly. I'll only speak up for something important."
            else -> "Watching. I'll speak up if something looks off."
        }
    }
}

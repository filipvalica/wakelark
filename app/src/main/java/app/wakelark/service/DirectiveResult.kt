package app.wakelark.service

/**
 * The shared contract for phone commands: every phone directive (`[[do: ...]]`) and every
 * local phone command ends in exactly one log line, tag `Directive`:
 *
 *     result kind=<kind> ok=<true|false> said="<what was spoken>"
 *
 * [begin] opens one result, [finish] closes it. Closing twice logs nothing the second time; a
 * result still open when the next one begins (or when [expire] runs) is closed as ok=false with
 * nothing said, so a command that dies silently still leaves its line.
 */
class DirectiveResult(private val onResult: (kind: String, ok: Boolean, said: String) -> Unit = { _, _, _ -> }, private val log: (String) -> Unit) {
    private var kind: String? = null
    private var held = false

    fun pending(): String? = kind

    fun begin(newKind: String) {
        kind?.let { log(line(it, false, "")); onResult(it, false, "") }
        kind = newKind
        held = false
    }

    /** Drops the open result without a line: the words turned out not to be a phone command. */
    fun cancel() { kind = null; held = false }

    /**
     * Keeps the open result open while a line is spoken: the outcome is not known yet (a player still starting).
     * [release] closes it with the checked outcome; the watchdog still closes it as not ok.
     */
    fun hold() { if (kind != null) held = true }

    /** Closes a held result with what the check found. */
    fun release(said: String, ok: Boolean = okOf(said)) { held = false; finish(said, ok) }

    /** Closes the open result with [said]; [ok] defaults to what the words sound like. No-op when none is open. */
    fun finish(said: String, ok: Boolean = okOf(said)) {
        val k = kind ?: return
        if (held) return
        kind = null
        log(line(k, ok, said))
        onResult(k, ok, said)
    }

    /** The open result never got an ending (watchdog): logged as not ok. */
    fun expire() { held = false; finish("", ok = false) }

    companion object {
        const val TAG = "Directive"
        const val NO_HANDLER_LINE = "I can't do that on the phone yet."
        private const val MAX_SAID = 160

        /** With test mode on, [said] is logged whole so the rig reads the full sentence. */
        fun line(kind: String, ok: Boolean, said: String, whole: Boolean = app.wakelark.util.LogText.whole()): String {
            val clean = app.wakelark.util.LogText.cut(said.replace(Regex("\\s+"), " ").replace('"', '\'').trim(), MAX_SAID, whole)
            return "result kind=$kind ok=$ok said=\"$clean\""
        }

        private val FAILED = Regex(
            "^(?:i )?(?:couldn't|could not|can't|cannot|can only see|didn't|did not|don't|do not)\\b|" +
                "\\b(?:isn't on your list|isn't installed|is not installed|not available|couldn't|can't do that)\\b|^open the clock app|^i need [^.]* first\\b|^screen access is still off",
            RegexOption.IGNORE_CASE,
        )

        /** Whether a spoken result reads as a success. A plain "I couldn't ..." sentence is the failure form. */
        fun okOf(said: String): Boolean = !FAILED.containsMatchIn(said.trim())
    }
}

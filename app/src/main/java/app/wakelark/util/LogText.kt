package app.wakelark.util

/**
 * How much of a spoken line reaches the log (v60, QA request 2026-11-06 23:38).
 *
 * Normally a line is cut short to keep the log small. With test mode on the whole line is logged, so the
 * desk rig can read every sentence from the app's own log. Message and call content stays private either
 * way: [isPrivate] is true while a text or call flow is running, and the caller marks the few message
 * lines spoken outside one (a reaction, a caller's name).
 */
object LogText {
    /** Whether test mode is on; swapped in tests. */
    @Volatile var testMode: () -> Boolean = { app.wakelark.testmode.TestMode.runId() != null }

    fun whole(): Boolean = testMode()

    /** [text] for the log: whole in test mode, else at most [max] characters. */
    fun cut(text: String, max: Int, whole: Boolean = whole()): String = if (whole) text else text.take(max)

    /** A phone line is private while a text or call flow is open (it may hold a name or a message). */
    fun isPrivate(textFlowIdle: Boolean, callFlowIdle: Boolean): Boolean = !textFlowIdle || !callFlowIdle
}

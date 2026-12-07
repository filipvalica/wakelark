package app.wakelark.calls

/**
 * Answers a ringing call by trying each way in turn until the ring stops.
 *
 * WHY: on the test phone the Phone permission read "Allowed" while the app was told it may
 * not answer calls (2026-10-27 21:22 and 21:24, also after toggling it), and pressing the call
 * notification's Answer button reported success while the phone kept ringing (19:21:47). So
 * no single way can be trusted to have worked: after each one the ring is checked, and the
 * next way is tried if it is still ringing. Pure, so the order and the checks are testable.
 */
class AnswerChain(
    private val ways: List<Pair<String, () -> Boolean>>,
    private val stillRinging: () -> Boolean,
    private val schedule: (Long, () -> Unit) -> Unit,
    private val log: (String) -> Unit = {},
    private val done: (String?) -> Unit,
) {
    companion object { const val CHECK_MS = 1_200L }

    fun start() = next(0)

    private fun next(i: Int) {
        if (i >= ways.size) { done(null); return }
        val (name, way) = ways[i]
        val tried = try { way() } catch (e: Exception) { log("$name failed: ${e.javaClass.simpleName} ${e.message}"); false }
        if (!tried) { next(i + 1); return }
        schedule(CHECK_MS) {
            if (stillRinging()) { log("$name: still ringing"); next(i + 1) } else done(name)
        }
    }
}

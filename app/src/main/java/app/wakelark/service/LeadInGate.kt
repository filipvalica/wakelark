package app.wakelark.service

/**
 * Holds back a very short first sentence of a streamed reply until the next piece of the
 * reply shows whether it was a lead-in to a phone action ("Starting it." before
 * `[[do: start the stopwatch]]`). The app acts first and reports once, so a lead-in that
 * would have been spoken before the action is dropped instead (2026-10-29: act first).
 *
 * A held sentence is let go with the next sentences, when the reply ends, or after a short
 * timeout ([HOLD_MS]) so a slow stream never leaves the first words unsaid. Pure Kotlin.
 */
class LeadInGate(private val maxWords: Int = MAX_WORDS) {
    private var held: List<String> = emptyList()
    private var decided = false

    val hasHeld: Boolean get() = held.isNotEmpty()

    /** [sentences]: the cleaned sentences just completed. Returns what to speak now. */
    fun offer(sentences: List<String>): List<String> {
        if (sentences.isEmpty()) return emptyList()
        if (held.isNotEmpty()) {
            val out = held + sentences
            held = emptyList()
            return out
        }
        if (!decided) {
            decided = true
            if (sentences.size == 1 && wordCount(sentences[0]) <= maxWords) {
                held = sentences
                return emptyList()
            }
        }
        return sentences
    }

    /** What was held, to speak now (timeout, or the reply ended). */
    fun release(): List<String> {
        val out = held
        held = emptyList()
        decided = true
        return out
    }

    /** The reply turned out to be an action: the lead-in is not spoken. */
    fun drop() {
        held = emptyList()
        decided = true
    }

    companion object {
        const val MAX_WORDS = 3
        const val HOLD_MS = 500L
        private fun wordCount(s: String) = s.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
    }
}

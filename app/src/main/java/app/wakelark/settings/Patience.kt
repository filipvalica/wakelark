package app.wakelark.settings

import java.util.Locale

/**
 * "Patience": the three timing settings (reply window, send delay, mid-answer pause) as one
 * choice. Each preset is a set of values for the three stored keys, so nothing new is saved
 * and a value set by hand still carries over: when the stored values match no preset the
 * choice reads as Custom and the sliders show. [NORMAL] equals the app's defaults exactly.
 * Quick and Relaxed are first guesses, to be tuned on a drive.
 */
enum class Patience(
    val label: String,
    /** How long it listens for you to start speaking, in seconds. */
    val replyWindowSeconds: Int,
    /** How long it waits after you stop before it answers, in ms. */
    val sendWaitMs: Long,
    /** The pause it allows inside an answer, in ms. */
    val answerPauseMs: Long,
    /**
     * How long a short command ("pause", "take a photo") waits after you stop before it runs
     * (EndpointPolicy.SHORT_GRACE_MS is [NORMAL]'s). Derived from the choice: no stored value.
     */
    val quickCommandWaitMs: Long = 900L,
    /**
     * Fewer words than this is held as a possible fragment and waits the send delay; this many
     * or more is sent at once when it reads complete (UtteranceHeuristics.MIN_COMPLETE_WORDS is
     * [NORMAL]'s). Lower sends short phrases sooner. Derived from the choice: no stored value.
     */
    val shortPhraseWords: Int = 4,
) {
    // Normal's pause 1.8 -> 2.5 s and Relaxed's 3.0 -> 3.5 s. The pause that ends a sentence used to be 1.8 s inside
    // the recognizer, and "Wait after you stop" (2.5 s) only applied to a sentence that trailed off, so he was cut off at
    // 1.8 s with the slider reading 2.5 s. Kept inside the session: no recognizer restart.
    QUICK("Quick", 10, 1500L, 1200L, 700L, 3),
    NORMAL("Normal", 15, 2500L, 2500L, 900L, 4),
    RELAXED("Relaxed", 25, 3500L, 3500L, 1200L, 5);

    /** The real numbers, for the line under the choice. */
    val numbers: String
        get() = numbers(answerPauseMs, quickCommandWaitMs, sendWaitMs, replyWindowSeconds)

    companion object {
        /** The preset whose three values equal the stored ones, or null for Custom. */
        fun fromValues(replyWindowSeconds: Int, sendWaitMs: Long, answerPauseMs: Long): Patience? =
            entries.firstOrNull { it.replyWindowSeconds == replyWindowSeconds && it.sendWaitMs == sendWaitMs && it.answerPauseMs == answerPauseMs }

        /**
         * The preset the timing values match; Custom (hand-set sliders) uses [NORMAL]'s quick-command wait
         * and short-phrase rule, so a hand-tuned install keeps today's behaviour.
         */
        fun effective(p: Patience?): Patience = p ?: NORMAL

        /** One-line status for the list: "Normal", or "Custom". */
        fun summary(p: Patience?): String = p?.label ?: "Custom"

        fun seconds(ms: Long): String = String.format(Locale.US, "%.1f", ms / 1000.0)

        /** What each number does, in the order he meets them; the same line for a preset and for Custom. */
        fun numbers(pauseMs: Long, quickMs: Long, trailingMs: Long, startSeconds: Int): String =
            "A ${seconds(pauseMs)} s pause ends your turn (${seconds(quickMs)} s after a few words), " +
                "${seconds(trailingMs)} s more when a sentence trails off, $startSeconds s to start talking"

        /**
         * v61, once: an install still on the old Normal or Relaxed numbers moves to the new pause, so it keeps its preset
         * name instead of reading Custom. The new pause, or null to leave the stored values alone.
         */
        fun movedPauseMs(replyWindowSeconds: Int, sendWaitMs: Long, answerPauseMs: Long): Long? = when {
            replyWindowSeconds == 15 && sendWaitMs == 2500L && answerPauseMs == 1800L -> NORMAL.answerPauseMs
            replyWindowSeconds == 25 && sendWaitMs == 3500L && answerPauseMs == 3000L -> RELAXED.answerPauseMs
            else -> null
        }
    }
}

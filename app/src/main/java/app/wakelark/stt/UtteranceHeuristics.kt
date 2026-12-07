package app.wakelark.stt

import app.wakelark.util.SpokenText

/**
 * Decides whether a Google STT result looks like the speaker stopped mid-thought.
 *
 * WHY: Google's recognizer ends the utterance on its own endpointing (~2 s of pause)
 * and ignores the app's silence-length extras, so a thinking pause cuts the speaker off:
 * 2026-10-24 11:18:43 it sent just "actually" after 2.5 s. When a result looks
 * unfinished the app keeps listening briefly and joins the pieces before sending.
 * Kept to a pure function so it is unit-testable without a device.
 */
object UtteranceHeuristics {
    /** Words an utterance rarely ends on when the thought is complete. */
    private val TRAILING_CONNECTORS = setOf(
        "and", "but", "so", "or", "because", "then", "also", "actually", "like", "um", "uh",
        "the", "a", "an", "to", "of", "for", "with", "in", "on", "at", "about", "from",
        "if", "that", "which", "when", "while", "i", "my", "your", "we", "it's", "is", "are",
        "was", "were", "maybe", "well", "okay", "ok", "anyway", "plus", "since", "until",
        // Contracted auxiliaries almost never end a spoken thought ("...because it doesn't").
        "doesn't", "don't", "didn't", "isn't", "aren't", "wasn't", "can't", "won't", "wouldn't",
        "couldn't", "shouldn't", "haven't", "hasn't", "i'm", "you're", "we're", "they're", "there's"
    )

    private val TRAILING_PHRASES = listOf(
        "first of all", "for example", "the thing is", "the problem is", "i think", "i want",
        "i need", "i noticed", "i've noticed", "number one", "number two", "number three",
        "one thing", "another thing", "the other thing", "what i mean", "in other words",
        "can you", "could you", "would you", "can we", "i'd like", "i was wondering"
    )
    private val LEAD_IN_OPENERS = setOf("so", "okay", "ok", "well", "alright", "right", "first", "also", "and", "but")
    /** Lead-in rule applies below this many words ("so first of all" = 4). */
    private const val SHORT_LEAD_IN_WORDS = 6

    /** Fewer words than this is treated as a fragment ("actually", "I have to"). */
    const val MIN_COMPLETE_WORDS = 4

    /**
     * Short replies that are complete on their own: confirmations must not wait.
     * "yeah", "no" and "sure" are deliberately NOT here: people use them as lead-ins
     * ("yeah... [pause] I don't want a button", 12:27:36, sent alone and cut the speaker off).
     * They take the continuation wait instead, which only costs ~2.5 s on a bare reply.
     */
    private val COMPLETE_SHORT = setOf(
        "yes", "yep", "yup", "nope", "correct", "go ahead", "do it",
        "yes go ahead", "yes do it", "stop", "cancel", "thanks", "thank you", "never mind",
        "that's right", "sounds good", "please do", "not yet",
        // Acknowledgements of a reply. 2026-10-29 17:36-18:31: "yeah understood", "got it understood",
        // "continue" and "thumbs up" each sat in the 2.5 s wait, six times in two hours, for nothing.
        "understood", "yeah understood", "okay understood", "ok understood", "got it understood",
        "got it", "okay got it", "ok got it", "continue", "go on", "thumbs up"
    )

    /** Long turns get a short grace wait even when they look complete: in a monologue a pause is usually thinking. */
    const val LONG_TURN_WORDS = 15
    const val UNFINISHED_WAIT_MS = 2500L
    const val LONG_TURN_WAIT_MS = 1500L

    /**
     * A sentence left on "because", "if", "and" is someone thinking (v65): 2026-11-17 18:05 "...I don't know if it's because"
     * was sent after the 2.5 s window while he was still working out the rest, in the car.
     */
    const val CONNECTOR_WAIT_MS = 4_500L
    /** Only real conjunctions, in a sentence of at least [CONJUNCTION_MIN_WORDS]: "turn the flashlight on" ends on "on" and is done. */
    private val CONJUNCTIONS = setOf("and", "but", "so", "or", "because", "if", "since", "until", "unless", "although", "though", "while", "whether")
    const val CONJUNCTION_MIN_WORDS = 4

    private val SPACES = Regex("\\s+")
    private fun words(text: String) = text.trim().split(SPACES)
    private fun lastWord(text: String) = words(text).last().lowercase().trim('.', '?', '!', ',', '"')

    fun endsOnConjunction(text: String): Boolean = words(text).size >= CONJUNCTION_MIN_WORDS && lastWord(text) in CONJUNCTIONS

    /** How long to keep listening after a result before sending; 0 = send now. */

    fun continuationWaitMs(text: String, unfinishedWaitMs: Long = UNFINISHED_WAIT_MS, minCompleteWords: Int = MIN_COMPLETE_WORDS): Long = when {
        endsOnConjunction(text) -> maxOf(unfinishedWaitMs, CONNECTOR_WAIT_MS)
        looksUnfinished(text, minCompleteWords) -> unfinishedWaitMs
        words(text).size >= LONG_TURN_WORDS &&
            text.lowercase().replace(Regex("[^a-z' ]"), "").trim() !in COMPLETE_SHORT ->
            if (unfinishedWaitMs == UNFINISHED_WAIT_MS) LONG_TURN_WAIT_MS else unfinishedWaitMs * 6 / 10
        else -> 0L
    }

    /** Extra listening windows allowed in a row for a monologue that looks complete at each pause. */
    const val MAX_CONTINUATIONS = 3

    /**
     * Windows allowed in a row while the last words are a hanging connector ("but I").
     *
     * 2026-10-29 16:50:22: a dictated note went through three continuations, then "but I" arrived
     * as the fourth piece and was sent as it stood; the cap had run out in the middle of a
     * sentence and the next thing he said began "yeah but on second thought". The cap only
     * guards a speaker who never stops, so a sentence left hanging may go on further.
     */
    const val MAX_HANGING_CONTINUATIONS = 8

    fun maxContinuations(text: String): Int = if (endsOnConnector(text)) MAX_HANGING_CONTINUATIONS else MAX_CONTINUATIONS

    /** Ends on "and", "but", "so" and the like: more is coming, however short it is ("yes but"). */
    fun endsOnConnector(text: String): Boolean {
        val last = lastWord(text)
        return last in TRAILING_CONNECTORS
    }

    /** [minCompleteWords]: Patience's short-phrase rule (default [MIN_COMPLETE_WORDS]). */
    fun looksUnfinished(text: String, minCompleteWords: Int = MIN_COMPLETE_WORDS): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        if (t.lowercase().replace(Regex("[^a-z' ]"), "").trim() in COMPLETE_SHORT) return false
        if (t.endsWith(",") || t.endsWith("-")) return true
        val words = t.split(Regex("\\s+"))
        if (words.size < minCompleteWords) return true
        val norm = SpokenText.norm(t, digits = false)
        // Openers he pauses after: "so first of all", "okay the thing is", "number one".
        if (TRAILING_PHRASES.any { norm.endsWith(it) }) return true
        // A short utterance that opens with a discourse marker is usually a lead-in.
        val first = norm.substringBefore(' ')
        if (words.size < SHORT_LEAD_IN_WORDS && first in LEAD_IN_OPENERS) return true
        val last = words.last().lowercase().trim('.', '?', '!', ',', '"')
        return last in TRAILING_CONNECTORS
    }
}

package app.wakelark.stt

/**
 * How long the recognizer session stays open after Google's "speech ended", before the
 * words so far are taken as the turn.
 *
 * WHY: on this phone Google almost never sends a final result, so every turn ends on this
 * wait. v30 cut it from 1.8 s to 0.9 s for speed, and 80 minutes later the user was cut off
 * three times in one interview (2026-10-27 18:26-18:29). The 18:28:00 turn, "right I think
 * it needs to pull reputable sources first", looked complete, so nothing listened on after
 * the 0.9 s and the rest of the answer was lost. Short commands keep the fast wait; once
 * someone has been talking for a few seconds or six words, a pause is thinking, and the
 * longer allowance (Settings, "Pause allowed mid-answer") applies. Staying in the same
 * session costs nothing in audio, unlike reopening the mic, which loses about 0.7 s.
 *
 * 2026-10-29 16:32:13: "I was able to test" (5 words, 1.9 s of speech) was sent 0.9 s into a
 * pause and he was cut off ("you interrupted me"). Google had ended the speech, he carried on,
 * and the resume recomputed the grace from the five words, which dropped it from 1.8 s to 0.9 s.
 * Speech that starts again after an end is itself the proof that the pause was thinking, so a
 * resumed session keeps the long allowance whatever the word count.
 */
object EndpointPolicy {
    const val SHORT_GRACE_MS = 900L
    /** Patience NORMAL's pause (v61: was 1.8 s). */
    const val DEFAULT_ANSWER_PAUSE_MS = 2500L
    /**
     * Was 8 words / 4 s in v36. 2026-10-28 16:47:09, "that worked for the first try" (6
     * words, about 2.7 s before the pause) was sent 0.9 s into a pause and he said he had
     * been cut off. A 6-word command now waits 0.9 s longer; being cut off costs a repeat.
     */
    const val ANSWER_WORDS = 6
    const val ANSWER_SPEECH_MS = 3_000L

    /** Whether the words so far read as an answer in progress rather than a quick command. */
    fun isAnswer(partial: String, speechMs: Long): Boolean {
        val t = partial.trim()
        if (t.isEmpty()) return false
        if (UtteranceHeuristics.looksUnfinished(t) && t.split(Regex("\\s+")).size >= UtteranceHeuristics.MIN_COMPLETE_WORDS) return true
        return t.split(Regex("\\s+")).size >= ANSWER_WORDS || speechMs >= ANSWER_SPEECH_MS
    }

    /**
     * A phone command that is complete as said ("take a photo", also with a lead-in marker such
     * as "hey") gets the short grace however many words it has: nothing more is coming, and the
     * long allowance only delayed the shutter by 0.9 s (2026-10-29 drive, findings 5.2).
     */
    fun isCompleteCommand(partial: String): Boolean = app.wakelark.camera.PhotoCommand.isCompleteAsSaid(partial)

    /**
     * How long after a recognised word Google's "speech started" may still hold the turn open with no
     * new words: long enough for the words of a real restart to arrive (they lag the start by about
     * 0.5 s). Road noise fires "speech started" every half second with no words, and before v61 each
     * one restarted the whole pause, so every car turn on 2026-11-12 ran to Google's own cutoff at
     * about 10 s: "Yeah understood thank you" was finished at 12:56:37.3 and sent at 12:56:47.9.
     */
    const val RESUME_LAG_MS = 1_200L

    /**
     * When the turn ends, as a delay from [now]: [graceMs] after the last new words ([lastWordsAt]),
     * or up to [RESUME_LAG_MS] past a later speech start ([lastBeginAt]) so a real restart can show
     * its words, never more than [RESUME_LAG_MS] past the pause. Before any words, the plain grace.
     */
    fun fallbackDelayMs(now: Long, lastWordsAt: Long, lastBeginAt: Long, graceMs: Long): Long {
        if (lastWordsAt == 0L) return graceMs
        val byWords = lastWordsAt + graceMs
        // A start before the last words is the one those words came from.
        if (lastBeginAt <= lastWordsAt) return byWords - now
        return maxOf(byWords, minOf(lastBeginAt + RESUME_LAG_MS, byWords + RESUME_LAG_MS)) - now
    }

    /**
     * After Google's own end of speech with no final, how long to wait before promoting the last
     * partial. The recognizer stops capturing audio at that point, so waiting out the rest of a
     * long answer-pause was deaf: 19 of 42 turns on 2026-11-14 were cut mid-sentence ("...on my
     * last") and sent. The rest of the pause is spent in a fresh listen instead.
     */
    const val PROMOTE_WAIT_MS = 700L

    /** Less than this left of the pause is not worth a fresh listen; the result is sent as before. */
    const val MIN_CONTINUATION_MS = 400L

    /** The delay for the no-final fallback: [PROMOTE_WAIT_MS] when a long wait with words is pending, else [fullMs]. */
    fun fallbackWaitMs(fullMs: Long, longWait: Boolean, hasWords: Boolean): Long =
        if (longWait && hasWords && fullMs >= PROMOTE_WAIT_MS + MIN_CONTINUATION_MS) PROMOTE_WAIT_MS else fullMs

    /** What is left of the pause after promoting early, or 0 when too little to listen on. */
    fun remainingAfterPromoteMs(fullMsNow: Long): Long = if (fullMsNow >= MIN_CONTINUATION_MS) fullMsNow else 0L

    /**
     * Speech this long with no words yet is someone talking whose words are late, not a short command (v65). 2026-11-17
     * 17:50:24 and 17:59:33 in the car: 0.9 to 4.7 s of speech, no partial yet, and the 0.9 s grace closed the session
     * on nothing, so the rest of the sentence was lost. Words lag speech by 0.5 s or more on the car link.
     */
    const val BLANK_SPEECH_MS = 800L

    /**
     * A complete command gets [shortGraceMs] unless [resumed] (the speaker carried on after a pause).
     * [shortGraceMs]: Patience's quick-command wait (default [SHORT_GRACE_MS]).
     */
    fun graceMs(partial: String, speechMs: Long, answerPauseMs: Long, resumed: Boolean = false, shortGraceMs: Long = SHORT_GRACE_MS): Long =
        if (!resumed && isCompleteCommand(partial)) shortGraceMs
        else if (resumed || isAnswer(partial, speechMs) || (partial.isBlank() && speechMs >= BLANK_SPEECH_MS)) maxOf(shortGraceMs, answerPauseMs)
        else shortGraceMs
}

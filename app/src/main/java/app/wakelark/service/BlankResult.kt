package app.wakelark.service

/**
 * What follows a recognizer result with no words inside a follow-up window. Pure, so the table
 * test in BlankResultTest holds it; VoiceService acts on the answer.
 *
 * The v52 drive lost seven requests the same way: the recognizer heard speech start and end, returned
 * nothing, and the app re-listened silently, so the user never knew to repeat. Speech heard and no words
 * now plays the "didn't catch that" cue (per Cue style: spoken line, tone, or nothing when Off) before
 * the window reopens. A blank with no speech at all (the recognizer closed early) still reopens silently.
 *
 * v63: the first such miss since the last heard words reopens silently and only the next one plays the
 * cue. On the 2026-11-15 drive (11:54:08, 11:56:35) the spoken cue landed on top of a sentence that was
 * just starting, and both were the first miss in their window.
 */
object BlankResult {
    enum class Next { REOPEN_SILENT, REOPEN_WITH_MISSED_CUE, END }

    /** Less than this left in the window is not worth reopening, unless speech was heard. */
    const val MIN_REMAINING_MS = 1_500L

    /**
     * v65: speech heard with no words reopens however little of the window is left, and the window gets at least this
     * much more. 2026-11-17 17:59:38 he spoke for 4.7 s, Google returned nothing with 0.85 s left, and the turn was dropped
     * with no cue, so he waited for a reply that never came ("I don't know why you stopped listening").
     */
    const val SPEECH_REOPEN_MS = 4_000L

    /**
     * [earlierSpeechMisses]: blanks with speech since words were last heard in this conversation.
     * [speechReopenUsed]: this window was already extended once for speech; road noise must not hold it open for ever.
     */
    fun next(inFollowUp: Boolean, windowOpen: Boolean, remainingMs: Long, heardSpeech: Boolean, earlierSpeechMisses: Int = 1,
             speechReopenUsed: Boolean = false): Next = when {
        !inFollowUp -> Next.END
        windowOpen && (remainingMs > MIN_REMAINING_MS || (heardSpeech && !speechReopenUsed)) -> if (heardSpeech && earlierSpeechMisses > 0) Next.REOPEN_WITH_MISSED_CUE else Next.REOPEN_SILENT
        else -> Next.END
    }
}

/** Whether speech that ended after its conversation did may open the microphone again. */
object LateSpeech {
    /** A line spoken from idle (a late Maps notice, a photo report) must not start a 15 s listening window. */
    fun mayReopenMic(voiceActive: Boolean): Boolean = voiceActive
}

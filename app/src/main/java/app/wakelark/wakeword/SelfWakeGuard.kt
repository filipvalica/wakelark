package app.wakelark.wakeword

/**
 * The assistant's own reply must not wake itself. 2026-11-05 12:37:15 and 12:37:20: the reply said
 * "say hey Isaac" aloud, the phone mic heard it and the wake model fired twice, stopping the reply that
 * had just said it. While an utterance containing the wake phrase is being spoken (and for [TAIL_MS]
 * after it ends, the room still rings), a wake detection is ignored. A person saying the phrase over a reply
 * that does not contain it still interrupts as before. Pure; the TTS engine feeds [started] and [ended].
 */
class SelfWakeGuard {
    companion object {
        /** The speaker and the room still carry the last words for a moment. */
        const val TAIL_MS = 1_500L
        /** An utterance whose start was never matched by an end (a dropped callback) stops counting after this. */
        const val MAX_SPEAKING_MS = 30_000L
    }

    @Volatile private var speakingPhrase = false
    @Volatile private var startedAt = 0L
    @Volatile private var endedAt = 0L

    /** An utterance with [text] starts playing. [phrase] is the wake phrase ("Hey Isaac"). */
    fun started(text: String, phrase: String, nowMs: Long) {
        speakingPhrase = WakePhraseText.contains(text, phrase) || WakePhraseText.soundsLikeWake(text)
        startedAt = nowMs
        endedAt = 0L
    }

    /** The utterance ended or failed. */
    fun ended(nowMs: Long) { endedAt = nowMs }

    /** True when a wake detection at [nowMs] is the reply saying the phrase. */
    fun blocks(nowMs: Long): Boolean {
        if (!speakingPhrase) return false
        if (endedAt == 0L) return nowMs - startedAt <= MAX_SPEAKING_MS
        return nowMs - endedAt <= TAIL_MS
    }
}

package app.wakelark.service

import app.wakelark.util.SpokenText

/**
 * "Keep listening after replies": after any reply or phone action the mic reopens for a set
 * time without the wake word, so a run of commands needs one wake. Reuses the follow-up window
 * (VoiceService.startFollowUpListening); this object only decides the length and the end phrases.
 *
 * Silence ends it with the normal end tone. "That's all", "thanks, that's it" and "stop listening"
 * end it at once, in any follow-up window, even with leading fillers ("but that's all").
 */
object KeepListening {
    const val DEFAULT_SECONDS = 8
    const val MIN_SECONDS = 3
    const val MAX_SECONDS = 20

    /** The follow-up window: the setting's seconds when the mode is on, else [normalMs] (the Silence timeout). */
    fun windowMs(on: Boolean, seconds: Int, normalMs: Long): Long =
        if (on) seconds.coerceIn(MIN_SECONDS, MAX_SECONDS) * 1000L else normalMs

    /**
     * After a reply: with the mode on the mic reopens; with it off the reply ends the conversation unless it asked
     * something (owner's decision 2026-11-30, "questions only"), so "Which alarm, 6 or 7?" takes one answer without the wake word.
     */
    fun reopenAfterReply(on: Boolean, lastLine: String): Boolean = on || asksQuestion(lastLine)

    /** The line ends in a question mark, ignoring closing quotes and brackets. */
    fun asksQuestion(line: String): Boolean = line.trimEnd { it.isWhitespace() || it in "\"')]\u201D\u2019" }.endsWith('?')

    /** After a phone action the mic reopens only when the mode is on and the user is still in a conversation. */
    fun reopenAfterAction(on: Boolean, voiceMode: Boolean): Boolean = on && voiceMode

    /** Spoken when an end phrase closes the conversation, so the stop is heard (the model used to answer "Okay." and the mic reopened). */
    const val END_LINE = "Okay, I'll stop listening."

    private val END = Regex(
        "^(?:(?:ok|okay|thanks|thank you|great|cool|but|so|and|yeah|yep|yes|no|well|alright|all right|oh|right|um|uh|hey isaac) )*" +
            "(?:${app.wakelark.commands.EndPhrases.alternation()})" +
            "(?: for now)?(?: thanks| thank you| please| isaac)*$",
    )

    /** True when [utterance] (as parsed, any case and punctuation) ends a kept-open conversation. */
    fun isEnd(utterance: String): Boolean {
        val s = SpokenText.norm(utterance)
        return s.isNotEmpty() && s.split(' ').size <= 11 && END.matches(s)
    }

    /**
     * An end phrase closes any follow-up window, with Keep listening on or off (v52: "but that's all" at 16:57
     * went to the model with the mode off). Never on a directive turn, which is the assistant's text.
     */
    fun closesWindow(inFollowUp: Boolean, directive: Boolean, utterance: String): Boolean =
        inFollowUp && !directive && isEnd(utterance)

    /** A bare "never mind" as the first words after a wake is a false wake: dismissed quietly, with Keep listening on or off. */
    fun dismissesFalseWake(firstAfterWake: Boolean, directive: Boolean, utterance: String): Boolean =
        firstAfterWake && !directive && app.wakelark.commands.EndPhrases.isFalseWakeDismissal(utterance)
}

/** What follows a phone action that finished with a tone and no spoken line (volume, flashlight, alarm). */
object PhoneControlEnd {
    enum class Next { REOPEN, END }

    /** The drive of 2026-11-03 18:27: the tone branch went straight to the wake word and "set the volume to eight" went nowhere. */
    fun next(keepListening: Boolean, voiceMode: Boolean): Next =
        if (KeepListening.reopenAfterAction(keepListening, voiceMode)) Next.REOPEN else Next.END

    /** The sound that says "done". Never the listening cue: hearing it and finding the mic shut read as a bug. */
    const val DONE_CUE = "done_tone"
}

/** "No" to "read it?" or "reply?": a refusal of one text, not an order to end everything. */
object TextDeclineEnd {
    enum class Next {
        /** Cancel tone, then the held reply carries on from where it stopped (the normal return to idle does it). */
        RESUME_HELD,
        /** Cancel tone, then the mic reopens for the next request. */
        REOPEN,
        /** Cancel tone, back to the wake word. */
        END,
    }

    fun next(declined: Boolean, hasHeldReply: Boolean, keepListening: Boolean, voiceMode: Boolean): Next = when {
        !declined -> Next.END
        hasHeldReply -> Next.RESUME_HELD
        KeepListening.reopenAfterAction(keepListening, voiceMode) -> Next.REOPEN
        else -> Next.END
    }
}

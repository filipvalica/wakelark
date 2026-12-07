package app.wakelark.timers

/**
 * The decisions around speaking a finished timer, lifted out of VoiceService so they have unit
 * tests (2026-10-29 review: the service wiring carried most of the risk of the timer work and
 * had none). Pure; [H] is the service's "what to do when speech ends" hook, a lambda there.
 *
 * Why this exists: a timer that finishes while the assistant is talking is said right after the
 * reply, before the hook waiting behind it (end the conversation after "Sent.", run a
 * [[do: ...]] command, resubmit a queued look). Three things went wrong with that:
 * the assistant's own directive text counted as the user answering the timer; the user talking
 * over the timer line dropped the hook (a promised "Calling Sam now" never ran); and a timer
 * that escalated to the ringing notification stayed queued and was spoken again over it.
 */
class TimerAnnouncer<H : Any> {
    private var behind: H? = null

    /** The hook waiting behind the timer line now being spoken, if any. */
    val waiting: H? get() = behind

    /** Speech ended with [hook] waiting: say the finished timer first, or run the hook now. */
    enum class Before { RUN_HOOK, SAY_TIMER_FIRST }

    fun beforeHook(timerQueued: Boolean, voiceMode: Boolean, inCall: Boolean): Before =
        if (timerQueued && handledByVoice(voiceMode, inCall)) Before.SAY_TIMER_FIRST else Before.RUN_HOOK

    /** The timer line is about to be spoken; [hook] runs when it ends. */
    fun park(hook: H) { behind = hook }

    /** The timer line ended normally: the hook to run, once. */
    fun take(): H? = behind.also { behind = null; skipNext = false }

    private var skipNext = false

    /**
     * The user talked over the timer line. Stopping the voice runs the speaking-done path at
     * once, and that one must open the mic for the user as after any barge-in (not run the
     * hook: an end-of-conversation hook would cut off the words just said). The hook stays
     * parked and [afterSpeech] hands it over at the end of the barge-in turn. The user heard
     * the reply that promised it, so the interruption is no reason to drop it.
     */
    fun bargeIn() { if (behind != null) skipNext = true }

    /**
     * Speech ended with no hook of its own: the parked hook, but not at the speaking-done that
     * the barge-in itself caused. Null when nothing waits.
     */
    fun afterSpeech(): H? {
        if (skipNext) { skipNext = false; return null }
        return take()
    }

    /** The conversation was torn down: nothing waits. */
    fun clear() { behind = null; skipNext = false }

    companion object {
        /**
         * Words answer a ringing timer only when the user said them. A directive turn is the
         * assistant asking the phone to act, and its text is not the user's answer.
         */
        fun mayAcknowledge(directive: Boolean): Boolean = !directive

        /** A timer that finishes during a phone call is handed to the notification: it rings as an ordinary alarm. */
        fun handledByVoice(voiceMode: Boolean, inCall: Boolean): Boolean = voiceMode && !inCall
    }
}

/** Whether a finished timer, an alert or an incoming text may be spoken now, checked in one order
 * for all three (VoiceService.maybeAnnounce). Each kind decides what to do with a wait: a timer
 * or text stays queued, an alert is held for the next pause.
 */
object AnnounceGate {
    enum class Wait { NONE, TURN, FLOW, REPLY, SENTENCE }

    /**
     * @param turnInFlight the assistant is mid-turn
     * @param midFlow a question or countdown is open (MidFlow.active), or the conversation's own question: the last
     *   reply asked something, or a call cut a reply off and its carry-on question comes first (VoiceService.threadOpen)
     * @param replyFlowOpen a text is being read or answered; a timer passes false, it may cut in
     * @param midSentence the user is mid-sentence in a conversation
     */
    fun wait(turnInFlight: Boolean, midFlow: Boolean, replyFlowOpen: Boolean, midSentence: Boolean): Wait = when {
        turnInFlight -> Wait.TURN
        midFlow -> Wait.FLOW
        replyFlowOpen -> Wait.REPLY
        midSentence -> Wait.SENTENCE
        else -> Wait.NONE
    }
}

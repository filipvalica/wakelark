package app.wakelark.service

import app.wakelark.util.SpokenText

/**
 * Why a reply was put on hold from outside, and whether it should carry on by itself.
 *
 * - TEXT: a text was announced while the reply was held. When the text is dealt with (read, skipped,
 *   replied) the reply goes on from the sentence it stopped at.
 * - HEADSET_DROP: the earbuds or the car went away (the output device was removed). If one comes
 *   back within [HEADSET_WINDOW_MS] the reply goes on.
 * - HEADSET_OUT: the headset is still connected but the call link dropped (both earbuds taken out,
 *   2026-11-03 13:55). Pause only: nothing says they are back in the ears, so the user carries on.
 * - CALL: a phone call took the audio. When it ends the phone says one line and asks.
 */
class Interruptions {
    enum class Reason { TEXT, HEADSET_DROP, HEADSET_OUT, CALL }

    var reason: Reason? = null
        private set
    private var atMs = 0L

    fun interrupted(r: Reason, nowMs: Long) { reason = r; atMs = nowMs }
    fun clear() { reason = null }

    /** A headset output came back. True once, when a dropped headset returned in time and the reply is still held. */
    fun headsetBack(nowMs: Long, hasHeldReply: Boolean): Boolean {
        if (reason != Reason.HEADSET_DROP) return false
        val ok = hasHeldReply && nowMs - atMs in 0..HEADSET_WINDOW_MS
        clear()
        return ok
    }

    /** The conversation that handled a text has ended. True once when the held reply should go on. */
    fun textHandled(hasHeldReply: Boolean): Boolean {
        if (reason != Reason.TEXT) return false
        clear()
        return hasHeldReply
    }

    /** The call is over. True when a reply was held for it (the phone then asks whether to carry on). */
    fun callEnded(hasHeldReply: Boolean): Boolean {
        if (reason != Reason.CALL) return false
        clear()
        return hasHeldReply
    }

    companion object {
        /**
         * A text announced over a held reply interrupts it only when the hold is recent and was not an explicit "pause":
         * a reply the user paused waits for them (HeldReplyRules), and one held for many minutes is a new conversation's business.
         */
        fun textInterrupts(hasHeldReply: Boolean, pausedByUser: Boolean, heldAgoMs: Long): Boolean =
            hasHeldReply && !pausedByUser && heldAgoMs in 0..HEADSET_WINDOW_MS

        const val HEADSET_WINDOW_MS = 60_000L
        const val CARRY_ON_LINE = "You had a call. Want me to carry on?"
    }
}

/** The answer to [Interruptions.CARRY_ON_LINE]. */
object CarryOnAnswer {
    enum class Answer { YES, NO }

    private val YES = Regex("^(?:(?:yes|yeah|yep|yup|sure|okay|ok|please|go ahead|go on) ?)+(?:carry on|continue|keep going|go ahead|go on|please)?$|^(?:carry on|continue|keep going|resume|go ahead|go on|pick up where you left off)(?: please)?$")
    private val NO = Regex("^(?:no|nope|nah|no thanks|no thank you|not now|not really|never mind|nevermind|cancel|forget it|skip it|stop|leave it)(?: thanks| thank you| please)?$")

    fun parse(utterance: String): Answer? {
        val s = SpokenText.norm(utterance, digits = false)
        if (s.isEmpty() || s.split(' ').size > 7) return null
        return when {
            NO.matches(s) -> Answer.NO
            YES.matches(s) -> Answer.YES
            else -> null
        }
    }
}

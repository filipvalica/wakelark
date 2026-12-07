package app.wakelark.service

import app.wakelark.util.SpokenText

/**
 * What the user says after a reply was cut short. Talking over the assistant stops it, but so did a cup,
 * a passing car and voices in a shop (peaks -36 to -40 dBFS, the
 * same level as the user's real "yeah I understood"), so a level test cannot tell them apart. The
 * rest of the reply is kept instead: nothing said, or "keep going", picks it up again;
 * "pause" keeps it for later; anything else is a new question and the rest is dropped.
 */
enum class ReplyHold {
    RESUME, PAUSE;

    companion object {

        private val RESUME_ALONE = Regex("^(?:(?:ok|okay|sorry|no|yes|yeah|alright) )*(?:please )?(?:you can )?(?:resume|continue|keep going|go on|carry on|keep reading|keep talking|go ahead|unpause|pick up where you left off|where were you)(?: please)?$")
        private val RESUME_IN_APOLOGY = Regex("\\b(?:keep going|go on|continue|carry on|resume)\\b")
        private val APOLOGY = Regex("\\b(?:sorry|didn't (?:say|mean|interrupt)|wasn't (?:talking|speaking)|not talking|just (?:a |some )?noise)\\b")
        private val PAUSE_SAID = Regex("^(?:(?:ok|okay|sorry|please) )?(?:pause|pause that|pause it|hold on|hang on|wait|stop|stop there|stop it|stop that|stop talking|one (?:sec|second|moment)|give me a (?:sec|second|minute)|hold that thought)(?: please| a (?:sec|second|minute))?$")

        fun parse(text: String): ReplyHold? {
            // "stop stop stop stop" went to the assistant: a repeated word counts once.
            val said = SpokenText.norm(text, digits = false)
                .replace(Regex("\\b([a-z']+)(?: \\1\\b)+"), "$1")
            if (said.isEmpty()) return null
            if (PAUSE_SAID.matches(said)) return PAUSE
            if (RESUME_ALONE.matches(said)) return RESUME
            val words = said.split(' ').size
            if (words <= 30 && APOLOGY.containsMatchIn(said) && RESUME_IN_APOLOGY.containsMatchIn(said)) return RESUME
            return null
        }

        /**
         * A call blocked [blocked] before the voice queue took them (VoiceService.holdForCall). Only reply sentences
         * are kept: they are already in [log], so they are not logged again, and fillers ("still working", the
         * expired line) are not in it and are dropped. They were queued after everything still unspoken, so they go
         * at the end of [held]; when a hold already existed they came from re-queuing it and go first.
         * True when any was added.
         */
        fun addBlocked(held: MutableList<String>, blocked: List<String>, log: List<String>, holdExisted: Boolean): Boolean {
            val reply = blocked.filter { it in log }
            if (holdExisted) held.addAll(0, reply) else held.addAll(reply)
            return reply.isNotEmpty()
        }
    }
}

/** Rules for a reply the user paused with "pause" versus one that was only talked over. */
object HeldReplyRules {
    /**
     * A silent follow-up window or a blank result resumes a held reply on its own only when the
     * hold came from a talk-over. A reply the user paused waits for an explicit "resume": an idle
     * timer line or a text announced meanwhile must not restart it unasked.
     */
    fun mayAutoResume(hasHeldReply: Boolean, pausedByUser: Boolean): Boolean = hasHeldReply && !pausedByUser

    /**
     * The stream is over when it said so or when its job is gone (a wake phrase cancelled it
     * while the reply was held). Without this the resumed reply never marked its end and the
     * turn stayed in flight.
     */
    fun streamEnded(heldStreamDone: Boolean, streamJobActive: Boolean): Boolean = heldStreamDone || !streamJobActive
}

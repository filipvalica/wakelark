package app.wakelark.media

import app.wakelark.util.SpokenText

/**
 * Spoken media commands, matched on the phone so "Hey Isaac, pause" acts at once instead of
 * waiting on the server. Only a whole short utterance counts: "pause the timer when the
 * caulk sets" is a sentence for the assistant, not a command.
 *
 * Pure Kotlin so the matching has unit tests; [MediaControl] does the Android side.
 */
enum class MediaCommand(val reply: String) {
    PAUSE("Paused."),
    PLAY("Playing."),
    NEXT("Skipping."),
    PREVIOUS("Going back a track."),
    REWIND("Back thirty seconds."),
    FORWARD("Forward thirty seconds."),
    /** Not media: "cancel" ends the conversation and goes back to the wake word. */
    STOP_LISTENING("Okay.");

    companion object {
        private const val WHAT = "(?: the| my| this| that)?(?: media| music| song| track| book| audiobook| audio| podcast| playback| video| it| that)?"
        private const val PLEASE = "(?: please| now)?"

        /** Words that end a conversation in any state (FUP-4, BRG-5). "forget it" and "never mind" are also caught by the text and call flows. */
        private val END_WORDS = app.wakelark.commands.EndPhrases.alternation(app.wakelark.commands.EndPhrases.IN_FLOWS)
        private val END_ONLY = Regex("^(?:$END_WORDS)$PLEASE$")
        /** A bare thank-you closes only inside a follow-up window: at the start of a request it is not an ending. */
        private val THANKS = Regex("^(?:thanks|thank you|thanks a lot|thank you very much|thanks so much|thank you so much)$PLEASE$")

        private val RULES = listOf(
            PAUSE to Regex("^(?:pause|stop playing|stop the (?:media|music|song|book|audiobook|audio|podcast|playback|video))$WHAT$PLEASE$"),
            PLAY to Regex("^(?:play|resume|unpause|keep playing|start playing|continue playing|continue the (?:book|audiobook|music|podcast))$WHAT$PLEASE$"),
            NEXT to Regex("^(?:skip|skip it|skip this|next (?:track|song|chapter)|skip (?:the |this |to the next )?(?:track|song|chapter)|play the next (?:track|song|chapter))$PLEASE$"),
            PREVIOUS to Regex("^(?:previous (?:track|song|chapter)|last (?:track|song|chapter)|go back a (?:track|song|chapter)|back a (?:track|song|chapter)|play the (?:previous|last) (?:track|song|chapter))$PLEASE$"),
            REWIND to Regex("^(?:rewind|rewind (?:it|that|a bit)|go back(?: a bit)?|go back (?:thirty|30) seconds|back (?:thirty|30) seconds|jump back)$PLEASE$"),
            FORWARD to Regex("^(?:fast forward|skip ahead|jump ahead|go forward (?:thirty|30) seconds|forward (?:thirty|30) seconds)$PLEASE$"),
            STOP_LISTENING to Regex("^(?:cancel|cancel that|${app.wakelark.commands.EndPhrases.alternation()})$PLEASE$"),
        )

        private val LEAD = Regex("^(?:(?:hey )?isaac )?(?:can you |could you |please )?")

        fun norm(s: String) = SpokenText.norm(s)

        /**
         * The command [utterance] is, or null when it is anything else. [closesOnThanks]: a bare
         * "thanks" or "thank you" ends the conversation, true only while a follow-up window is open.
         */
        fun parse(utterance: String, closesOnThanks: Boolean = false): MediaCommand? {
            val said = norm(utterance).replace(LEAD, "").trim()
            if (said.isEmpty() || said.split(' ').size > 7) return null
            if (closesOnThanks && THANKS.matches(said)) return STOP_LISTENING
            return RULES.firstOrNull { (_, re) -> re.matches(said) }?.first
        }

        /**
         * "I'm done" or "goodbye" as a whole utterance. The text and call flows do not know these,
         * so inside a flow VoiceService hands them over as "cancel".
         */
        fun isEndPhrase(utterance: String): Boolean {
            val said = norm(utterance).replace(LEAD, "").trim()
            return said.isNotEmpty() && said.split(' ').size <= 7 && END_ONLY.matches(said)
        }
    }
}

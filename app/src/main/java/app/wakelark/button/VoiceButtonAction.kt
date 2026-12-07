package app.wakelark.button

/** What the headset, earbud or car voice button does in each state (BRG-1, BRG-2). */
enum class VoiceButtonAction {
    /** Not in a conversation: start one. */
    START,
    /** The assistant is talking a reply: cut in, keep the rest (held reply). */
    INTERRUPT_SPEECH,
    /** Listening, thinking or any other step: cancel with the cancel tone and drop the request. */
    CANCEL;

    companion object {
        /** [thinking]: the request is sent and no reply text has come back yet. */
        fun decide(voiceActive: Boolean, thinking: Boolean, speaking: Boolean): VoiceButtonAction = when {
            !voiceActive -> START
            thinking -> CANCEL
            speaking -> INTERRUPT_SPEECH
            else -> CANCEL
        }
    }
}

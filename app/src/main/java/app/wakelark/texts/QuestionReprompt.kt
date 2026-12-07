package app.wakelark.texts

import app.wakelark.calls.CallFlow

/** What to say when a question of the text flow gets no answer (END-4, END-5). */
object QuestionReprompt {
    /** [misses]: silent windows so far for this question. 0 = restate it short; 1 = offer the valid answers; more = give up (null). */
    fun line(state: TextReplyFlow.State, misses: Int): String? = when (misses) {
        0 -> when (state) {
            TextReplyFlow.State.OFFERED -> "Read it?"
            TextReplyFlow.State.READ -> "Reply?"
            TextReplyFlow.State.DICTATING -> "What should I say?"
            else -> null
        }
        1 -> when (state) {
            TextReplyFlow.State.OFFERED -> "Say yes to hear it, or no to skip it."
            TextReplyFlow.State.READ -> "Say yes to reply, or no to skip."
            TextReplyFlow.State.DICTATING -> "Say your message, or say cancel."
            else -> null
        }
        else -> null
    }

    /**
     * The same two steps for the call flow's questions (END-4, END-5). [choices]: the names on offer
     * at "which one?", in the order asked. "Answer?" for a ringing call is not asked again: the phone
     * is ringing and silence leaves it ringing.
     */
    fun callLine(state: CallFlow.State, misses: Int, choices: List<String>): String? = when (misses) {
        0 -> when (state) {
            CallFlow.State.CHOOSING -> if (choices.size < 2) null else choices.dropLast(1).joinToString(", ") + " or " + choices.last() + "?"
            CallFlow.State.DICTATING -> "What should I say?"
            CallFlow.State.CONFIRMING -> "Send it?"
            else -> null
        }
        1 -> when (state) {
            CallFlow.State.CHOOSING -> if (choices.size < 2) null else "Say " + ORDINAL_WORDS.take(choices.size).dropLast(1).joinToString(", ") +
                " or " + ORDINAL_WORDS[choices.size - 1] + ", or say cancel."
            CallFlow.State.DICTATING -> "Say your message, or say cancel."
            CallFlow.State.CONFIRMING -> "Say yes to send, or no to cancel."
            else -> null
        }
        else -> null
    }

    private val ORDINAL_WORDS = listOf("the first one", "the second one", "the third one")
}

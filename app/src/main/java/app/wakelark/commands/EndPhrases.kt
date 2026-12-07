package app.wakelark.commands

/**
 * The one list of phrases that end a conversation. KeepListening (any follow-up window) and
 * MediaCommand (a whole utterance at any time) both build their patterns from it, and the
 * docs page "How Wakelark decides" prints it, so the two can no longer drift apart (v54: they had
 * two different lists). Pure Kotlin.
 *
 * [PHRASES] are matched as a whole short utterance, lower case, punctuation removed; an apostrophe
 * is optional ("thats all" matches). [IN_FLOWS] are the ones the text and call flows also accept as
 * "cancel" ("I'm done" in the middle of a reply).
 */
object EndPhrases {
    val PHRASES: List<String> = listOf(
        "that's all", "that is all", "that's it", "that is it", "that'll be all", "that will be all",
        "that's all for now", "that's it for now", "thanks that's all", "thank you that's all",
        "stop listening", "stop the conversation", "end the conversation", "go to sleep",
        "we're done", "i'm done", "i am done", "all done", "nothing else",
        "never mind", "nevermind", "forget it", "goodbye", "good bye",
    )

    val IN_FLOWS: List<String> = listOf("i'm done", "i am done", "forget it", "goodbye", "good bye")

    /** Bare phrases that, as the whole first utterance after a wake, dismiss a false wake without a reply or tone. */
    private val DISMISSALS = setOf("never mind", "nevermind", "never mind that", "forget it")

    fun isFalseWakeDismissal(utterance: String): Boolean = app.wakelark.util.SpokenText.norm(utterance) in DISMISSALS

    /** A regex alternation (no group) over [phrases], longest first so "that's all for now" wins over "that's all". */
    fun alternation(phrases: List<String> = PHRASES): String =
        phrases.sortedByDescending { it.length }.joinToString("|") { it.replace("'", "'?") }
}

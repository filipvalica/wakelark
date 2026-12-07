package app.wakelark.commands

import app.wakelark.util.SpokenText

/**
 * "What can I say?" and its variants. Whole sentence only: "can you help me with the
 * gutters", "what can I say to my landlord" and "help me pick one" are for the assistant.
 */
object HelpCommand {
    private val SAID = Regex(
        "^(?:what can i (?:say|ask)(?: you)?|what (?:else )?can you do|what are (?:the |your |my )?(?:commands|voice commands|phone commands)|" +
            "what commands (?:are there|do you (?:know|have|understand)|can i (?:say|use))|(?:list|show|tell)(?: me)? (?:the |your |all )?(?:the )?(?:commands|phone commands|voice commands)|" +
            "how do i use (?:this|you|the app)|what can (?:the|this) (?:phone|app) do)" +
            "(?: (?:here|now|again|on the phone|on this phone))?(?: please| isaac| thanks)*$",
    )
    /**
     * Bare "help" and "help me": only as the first words of a conversation. Inside a follow-up
     * window they can be the answer to something the assistant just asked, and "I need help" is
     * left out entirely because it may be a real call for help. "What are
     * my options", "what are the options" and "what do you do" are ordinary follow-ups.
     */
    private val BARE = Regex("^(?:help|help me)(?: please| isaac| thanks)*$")
    private val LEAD = Regex("^(?:(?:hey )?isaac )?(?:(?:ok|okay|so|um|uh|hey) )*")

    /** In camera mode "how do I use this" asks about what the frame shows: it goes to the look call, not here. */
    private val ABOUT_FRAME = Regex("^how do i use this\\b.*")

    fun matches(utterance: String, startsConversation: Boolean = true, cameraActive: Boolean = false): Boolean {
        val s = SpokenText.norm(utterance, digits = false).replace(LEAD, "").trim()
        if (cameraActive && ABOUT_FRAME.matches(s)) return false
        return s.isNotEmpty() && (SAID.matches(s) || (startsConversation && BARE.matches(s)))
    }
}

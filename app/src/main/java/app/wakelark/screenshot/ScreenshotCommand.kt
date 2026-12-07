package app.wakelark.screenshot

import app.wakelark.util.SpokenText

/**
 * "Take a screenshot", "look at my screen", "what's on my screen": the phone captures its own
 * screen and sends it to the assistant with what was said, the way a look sends a photo.
 * Never a screenshot that is not sent.
 *
 * Whole sentence only, after the same kind of lead-in a photo command allows. "Look at the
 * screen size of this phone" and "my screen is cracked, what should I do" are for the
 * assistant: after "screen" only the end, "please", or "and ..." may follow.
 *
 * [question] is the ask that came with it ("and tell me what this says"), or null.
 * [bare] is true for the plain noun form ("take a screenshot"), which is complete as said;
 * "look at my screen" may be followed by a question after a breath, so it waits normally.
 */
data class ScreenshotCommand(val question: String?, val bare: Boolean) {
    /** What goes to the assistant as the user's message. */
    fun message(): String = question?.let { "Here is a screenshot of my screen. $it" } ?: "Here is a screenshot of my screen."

    companion object {
        private const val NOUN = "(?:screenshot|screen shot|screen capture|screen grab)"
        private const val VERB = "(?:take|grab|get|capture|make|snap|do)"
        private const val OF = "(?: of (?:this|that|it|my screen|the screen|my phone|this screen|my phone screen|what's on my screen|what is on my screen))"
        private const val SCREEN = "(?:my |the |this )?(?:phone )?screen"
        private const val TAIL = "(?: please| now| isaac)*"

        private val TAKE = Regex(
            "^$VERB (?:a |another |the |one )?$NOUN$OF?$TAIL$|" +
                "^$NOUN(?: of)?(?: this| that| it| my screen| the screen)?$TAIL$",
        )
        private val SHOT_THEN_ASK = Regex("^$VERB (?:a |another |the |one )?$NOUN$OF? and (?:then )?(.+)$")
        private val LOOK = Regex(
            "^(?:(?:look at|check|read|view|see) $SCREEN|what(?:'s| is) on $SCREEN(?: right now| now)?|" +
                "what do you see on $SCREEN|what am i looking at on $SCREEN|(?:can|could) you see $SCREEN)" +
                "(?:$TAIL|(?: and| then| to) (.+))$",
        )
        private val LEAD = Regex("^(?:(?:hey|ok|okay|so|actually|alright|all right|now|well|um|uh|please) )*(?:isaac )?(?:(?:hey|ok|okay|so|please|just) )*(?:(?:can you|could you|would you|please|just) )*")
        private val FILLER = Regex("^(?:tell me|show me|let me know)\\b ?")

        private fun norm(s: String) = SpokenText.norm(s.replace("’", "'"))

        fun parse(utterance: String): ScreenshotCommand? {
            val said = norm(utterance).replace(LEAD, "").trim()
            if (said.isEmpty() || said.split(' ').size > 30) return null
            if (said.split(' ').size <= 9 && TAKE.matches(said)) return ScreenshotCommand(null, bare = true)
            SHOT_THEN_ASK.matchEntire(said)?.let { m -> return ScreenshotCommand(clean(m.groupValues[1]), bare = false) }
            LOOK.matchEntire(said)?.let { m -> return ScreenshotCommand(clean(m.groupValues[1]), bare = false) }
            return null
        }

        private fun clean(rest: String): String? {
            var r = rest.trim()
            while (true) {
                val next = r.replace(FILLER, "").trim()
                if (next == r) break
                r = next
            }
            return r.ifBlank { null }
        }

        /** A plain "take a screenshot" is complete as said: no continuation wait. */
        fun isCompleteAsSaid(utterance: String): Boolean = parse(utterance)?.bare == true
    }
}

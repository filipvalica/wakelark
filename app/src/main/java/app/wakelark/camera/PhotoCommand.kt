package app.wakelark.camera

import app.wakelark.util.SpokenText

/**
 * Spoken camera commands, for a phone in a dash or chest mount:
 *  - [Take]: "take a photo". Saved to the gallery and nothing else, like a dash cam.
 *  - [Look]: "take a look at this, is this wired right?". Shot, then sent to the assistant
 *    with the whole sentence, so it answers about what the camera sees.
 *
 * "Look" needs "this" or "that" after it ("take a look at the weather" is a question for
 * the assistant, not the camera). Pure Kotlin so the matching has unit tests; [VoicePhoto]
 * does the Android side.
 *
 * 2026-10-28 20:29-20:31: "can you take a picture of this and tell me which one to get",
 * "take a photo and look at it" and "take a picture of this piece" all went to the assistant,
 * which told the user to take the photo himself. The old patterns only allowed a fixed list
 * after "of" and nothing between the shot and "and tell". Every pattern is still anchored at
 * the start of the sentence, so a complaint that merely mentions a photo ("I just asked you
 * to take a photo and look at it") stays with the assistant.
 */
sealed class PhotoCommand {
    object Take : PhotoCommand()
    /**
     * [target]: a far target the user named ("take a picture of that license plate", "what does
     * that sign say"). The phone finds it, zooms toward it and reads it from a full-resolution
     * still (ZoomPlan), instead of sending one wide photo.
     */
    data class Look(val question: String?, val target: Boolean = false) : PhotoCommand()

    companion object {
        private const val SHOT = "(?:a |another |the )?(?:photo|picture|pic|snapshot|snap|shot|photograph)"
        private const val VERB = "(?:take|snap|grab|capture|get)"

        /** "of this piece", "of the road", "of my tire": a pointer plus up to three words, never "and" (that starts the ask). */
        private const val OF_THING = "(?: of (?:this|that|these|those|it|here|the|my|our|his|her|their)(?: (?!and\\b)[a-z0-9']+){0,3})"
        private val TAKE = Regex(
            "^$VERB $SHOT$OF_THING?(?: please| now| isaac)*$|" +
                "^take another(?: one)?(?: please| now| isaac)*$|" +
                "^(?:photo|picture|snapshot) (?:please|now)$",
        )
        private val LOOK = Regex(
            "^(?:(?:take|have|get) a (?:look|peek)(?: at)? (?:this|that|these|this one|that one)|look at (?:this|that|these)|" +
                "check (?:this|that) out|(?:can|could) you see (?:this|that)|what am i looking at)(.*)$",
        )

        /**
         * "take a picture of this and tell me which one to get": shot first, then the ask. Only
         * camera verbs and camera nouns here: "get a shot and tell me if it hurts" is not a photo.
         */
        private const val ASK_VERB = "(?:take|snap|grab|capture)"
        private const val ASK_SHOT = "(?:a |another |the )?(?:photo|picture|pic|snapshot|photograph)"
        private val SHOT_THEN_ASK = Regex(
            "^$ASK_VERB $ASK_SHOT$OF_THING? and (?:then )?((?:tell|show|send|look|check|see|let|read|explain|identify|what|which|is|are|how|can|could)\\b.*)$",
        )

        /** Words that only point back at the photo; what is left after them is the question. */
        private val ASK_FILLER = Regex(
            "^(?:(?:look|check|see|read)(?: at)? (?:it|this|that|them|these)(?: out)?|tell me|show me|let me know)\\b ?",
        )

        /**
         * Things only a camera reads. "Text", "number", "address", "display" and "screen" are left
         * out on purpose: "what does the text say" and "read the number" follow a message read
         * aloud and belong to texts or the assistant, and a screen is a screenshot.
         * After "that" or "those" any of these is a visual cue.
         */
        private const val PHYSICAL = "(?:sign|signs|plate|board|billboard|label|menu|poster|notice|banner|marquee|tag|placard|flyer|price|prices)"
        /** After "the", only things that are almost always out the window; the rest need a cue like "over there". */
        private const val THE_OK = "(?:sign|signs|plate|billboard|marquee|placard|menu board|menu)"
        private const val CUE = "(?: over there| up there| ahead| across the street| out there| in front of me)"
        private const val ADJ = "(?:[a-z0-9']+ ){0,2}"
        private const val SUBJECT = "(?:(?:that|those) $ADJ$PHYSICAL$CUE?|the $ADJ(?:$THE_OK$CUE?|$PHYSICAL$CUE))"
        private const val NOT_A_THING = "(?:one|thing|things|stuff|there|it|them|over there|one over there)"
        private val TARGET_TAKE = Regex(
            "^$VERB $SHOT of (?:that|those) (?!$NOT_A_THING(?: |$))(?!and\\b)((?:[a-z0-9']+)(?: (?!and\\b)[a-z0-9']+){0,2})(?: please| now| isaac)*$",
        )
        private val TARGET_READ = Regex(
            "^(?:what (?:does|do) $SUBJECT say|" +
                "read (?:me )?$SUBJECT|" +
                "what(?:'s| is) (?:written )?on $SUBJECT)(?: please| now| isaac)*$",
        )

        /** A pointer ("of this piece") means something is in view and a question may follow. */
        private val POINTING = Regex(" of (?:this|that|these|those)\\b")

        /**
         * What may come before the command: a closed list of discourse markers ("hey", "okay",
         * "so", "actually"...), the assistant's name, and polite openers. Closed on purpose: any
         * other opening clause ("I just asked you to take a photo") keeps the sentence with the
         * assistant. 2026-10-29: "hey take a look at this" has a "hey" with no name and missed.
         */
        private val LEAD = Regex("^(?:(?:hey|ok|okay|so|actually|alright|all right|now|well|um|uh|please) )*(?:isaac )?(?:(?:hey|ok|okay|so|please|just) )*(?:(?:can you|could you|would you|please|just) )*")

        fun norm(s: String) = SpokenText.norm(s)

        private fun said(utterance: String) = norm(utterance).replace(LEAD, "").trim()

        fun parse(utterance: String): PhotoCommand? {
            val said = said(utterance)
            if (said.isEmpty()) return null
            if (said.split(' ').size <= 10 && (TARGET_TAKE.matches(said) || TARGET_READ.matches(said))) return Look(said, target = true)
            if (said.split(' ').size <= 9 && TAKE.matches(said)) {
                // "Take a picture of this piece" was said to have the assistant look at it
                // (2026-10-28 20:31:25, mid-conversation about a label). A Look saves the photo
                // too, so pointing at something sends it; a bare "take a photo" only saves.
                return if (POINTING.containsMatchIn(said)) Look(null) else Take
            }
            LOOK.matchEntire(said)?.let { m ->
                val rest = m.groupValues[1].trim().ifBlank { null }
                return Look(rest)
            }
            SHOT_THEN_ASK.matchEntire(said)?.let { m ->
                var rest = m.groupValues[1].trim()
                while (true) {
                    val next = rest.replace(ASK_FILLER, "").trim().removePrefix("and ").trim()
                    if (next == rest) break
                    rest = next
                }
                return Look(rest.ifBlank { null })
            }
            return null
        }

        /**
         * A plain "take a photo" is complete as said, so it is sent without the continuation
         * wait. "Take a picture of this piece" points at something, and "... and tell me what
         * it is" often follows after a breath: that one gets the normal
         * wait, so the question is not lost to a silent save.
         */
        fun isCompleteAsSaid(utterance: String): Boolean = parse(utterance).let { it == Take || (it is Look && it.target) }
    }
}

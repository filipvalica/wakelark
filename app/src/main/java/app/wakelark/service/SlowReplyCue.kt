package app.wakelark.service

import app.wakelark.settings.CueMode

/**
 * The wait between the end of the user's speech and the first spoken word of the reply.
 *
 * Owner decision, 2026-10-29 (CUE-5): the thinking tick starts as soon as the "heard you" tone
 * has finished, for every turn that goes to the server, and stops at the first spoken word. It
 * used to start 1 s after the first reply text, when speech was already under way, so the wait
 * before it was silence: median 4.8 s speech end to first word, 22 of 47 turns 5 s or more.
 * The older "tick after 4 s with no text" rule is gone with that.
 *
 * Past [STILL_WORKING_MS] with no reply text a spoken "Still working on it." is queued once
 * (LAT-1). It is queued like a reply sentence, ahead of the reply, so it never opens the mic.
 */
object SlowReplyCue {
    /** The tick's volume, times the cue volume slider. It was 0.3 and could not be heard in a car. */
    const val TICK_VOLUME = 0.6f
    /** Breath between the end of the tone and the first tick. */
    const val GAP_MS = 100L
    const val STILL_WORKING_MS = 6_000L
    const val STILL_WORKING_LINE = "Still working on it."
    /** After the filler line, the tick comes back once it has been said. */
    const val RESUME_TICK_MS = 1_200L

    /** When the first tick plays, counted from the send, given the milliseconds left in the tone just played. */
    fun firstTickDelayMs(toneRemainingMs: Long): Long = toneRemainingMs.coerceAtLeast(0L) + GAP_MS

    /**
     * What the slow-reply cue is for [mode] (v54, follows Cue style): Spoken says the line, Tones keeps
     * the tick going and says nothing, Off plays nothing. The tick itself is already off in Off mode.
     */
    fun stillWorkingLine(mode: CueMode): String? = if (mode == CueMode.SPOKEN) STILL_WORKING_LINE else null

    /**
     * The filler line rotates: six short phrases cycled in order, so the same one never comes twice
     * in a row (2026-11-05 14:03: every slow turn said the same sentence). The first is [STILL_WORKING_LINE].
     */
    val STILL_WORKING_LINES: List<String> = listOf(
        STILL_WORKING_LINE, "One moment.", "Still on it.", "Almost there.", "Still thinking.", "Bear with me.",
    )

    class Rotation(startAt: Int = 0) {
        private var i = Math.floorMod(startAt, STILL_WORKING_LINES.size)

        /** The next phrase; the sequence is a cycle, so a repeat back to back cannot happen. */
        fun next(): String = STILL_WORKING_LINES[i].also { i = (i + 1) % STILL_WORKING_LINES.size }
    }

    /** Like [stillWorkingLine], drawing the phrase from [rotation] (used only when a line is spoken). */
    fun stillWorkingLine(mode: CueMode, rotation: Rotation): String? = if (mode == CueMode.SPOKEN) rotation.next() else null

    fun stillWorkingDue(turnActive: Boolean, replyTextSeen: Boolean, alreadySaid: Boolean, held: Boolean): Boolean =
        turnActive && !replyTextSeen && !alreadySaid && !held
}

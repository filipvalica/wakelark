package app.wakelark.camera

import app.wakelark.settings.CueMode

/**
 * What a burst look says and plays around its capture window. The first burst began
 * counting the moment "Pan slowly" started, so the window was gone before the user could move the
 * phone, and nothing told them when to start or stop. Now: the lead ("Pan slowly" in Spoken, nothing
 * in Tones, which has no words for it), then a start tone once the lead has finished, then the whole
 * window, then a done tone. Cue style Off plays nothing; the spoken result still follows. Pure, so the
 * table test holds it; VoiceService plays the pieces.
 */
object BurstCues {
    enum class Lead { SPOKEN_PAN, NONE }

    data class Steps(val lead: Lead, val startTone: Boolean, val doneTone: Boolean)

    /** Gap between the end of the lead and the start tone. */
    const val GAP_MS = 150L
    /** A lead that never reports its length must not hold the window back for long. */
    const val MAX_LEAD_MS = 2_500L

    fun steps(mode: CueMode): Steps = when (mode) {
        CueMode.SPOKEN -> Steps(Lead.SPOKEN_PAN, startTone = true, doneTone = true)
        CueMode.TONES -> Steps(Lead.NONE, startTone = true, doneTone = true)
        CueMode.OFF -> Steps(Lead.NONE, startTone = false, doneTone = false)
    }

    /** How long after the lead began the start tone plays and the capture window opens. */
    fun windowOpensAfterMs(leadMs: Long): Long = leadMs.coerceIn(0L, MAX_LEAD_MS) + GAP_MS

    /** The line for a look that ended with nothing usable; never a silent end. */
    const val NO_PICTURE = "I couldn't get a picture. Say look to try again."
}

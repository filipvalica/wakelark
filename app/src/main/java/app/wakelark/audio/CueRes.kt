package app.wakelark.audio

import app.wakelark.R

/**
 * Cue name (a res/raw basename, as stored in prefs) to its resource id. One map for
 * SettingsActivity's previews and VoiceService's playback; until 2026-10-29 each had its own
 * copy, and they had drifted. The names come from settings/CueSounds.kt.
 */
object CueRes {
    /** 0 for "none" or a name with no file, which playCue treats as "play nothing". */
    fun id(name: String): Int = when (name) {
        "ack_tone"        -> R.raw.ack_tone
        "ack_chirp_01"    -> R.raw.ack_chirp_01
        "ack_chirp_02"    -> R.raw.ack_chirp_02
        "thinking_tick"   -> R.raw.thinking_tick
        "processing_tick" -> R.raw.processing_tick
        "tick_click_01"   -> R.raw.tick_click_01
        "end_falling"     -> R.raw.end_falling
        "end_chime_02"    -> R.raw.end_chime_02
        "end_chime_03"    -> R.raw.end_chime_03
        "stt_accept_01"   -> R.raw.stt_accept_01
        "stt_accept_fall" -> R.raw.stt_accept_fall
        "error_tone"      -> R.raw.error_tone
        "lap_click"       -> R.raw.lap_click
        "cancel_tone"     -> R.raw.cancel_tone
        "done_tone"       -> R.raw.done_tone
        else              -> 0
    }
}

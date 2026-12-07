package app.wakelark.settings

/**
 * "Cue style": tones, spoken words, or nothing. Stored as the additive key `cue_mode`
 * ([stored]); an install that has none derives it from the older keys, so a saved choice
 * carries over: the spoken-cues switch on reads as Spoken, all four role sounds on "none"
 * reads as Off, anything else as Tones. Choosing a style also writes the old spoken-cues
 * switch, so code and older builds that read it keep working. Off is applied in
 * SettingsManager's sound getters, so the four sound choices survive a round trip.
 */
enum class CueMode(val stored: String, val label: String) {
    TONES("tones", "Tones"),
    SPOKEN("spoken", "Spoken"),
    OFF("off", "Off");

    companion object {
        fun fromStored(stored: String?): CueMode? = entries.firstOrNull { it.stored == stored }

        /** [stored] if it is a cue mode, else derived from the old keys (raw role choices, before any Off override). */
        fun derive(stored: String?, spokenCues: Boolean, rawSounds: List<String>): CueMode =
            fromStored(stored) ?: when {
                spokenCues -> SPOKEN
                rawSounds.isNotEmpty() && rawSounds.all { it == CueSounds.NONE } -> OFF
                else -> TONES
            }

        fun summary(mode: CueMode): String = when (mode) {
            TONES -> "tone cues"
            SPOKEN -> "spoken cues"
            OFF -> "cues off"
        }
    }
}

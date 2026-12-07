package app.wakelark.settings

/**
 * The single "Voice" picker: the phone's default, then every installed voice grouped under its
 * language. Picking a voice writes both stored keys (tts_language and tts_voice_name); picking
 * the default clears both. Pure: SettingsActivity reads the installed voices and passes them in.
 */
object VoiceChoice {
    /** A row of the picker: a language heading, the default, or a voice. */
    data class Entry(val label: String, val language: String, val voiceName: String, val heading: Boolean)

    fun entries(defaultLabel: String, voicesByLanguage: Map<String, List<String>>): List<Entry> {
        val out = mutableListOf(Entry(defaultLabel, "", "", heading = false))
        for (language in voicesByLanguage.keys.sorted()) {
            val voices = voicesByLanguage[language].orEmpty()
            if (voices.isEmpty()) continue
            out += Entry(language, language, "", heading = true)
            for (v in voices) out += Entry(v, language, v, heading = false)
        }
        return out
    }

    /** Index of the saved choice in [entries]; 0 (the default) when it is blank or no longer installed. */
    fun selectedIndex(entries: List<Entry>, voiceName: String): Int =
        if (voiceName.isBlank()) 0 else entries.indexOfFirst { !it.heading && it.voiceName == voiceName }.coerceAtLeast(0)

    /** The line under the row: the voice, with its language, or the default. */
    fun summary(defaultLabel: String, language: String, voiceName: String): String = when {
        voiceName.isBlank() -> defaultLabel
        language.isBlank() -> voiceName
        else -> "$voiceName, $language"
    }

    /** "System default" plus the voice it resolves to, when known: "System default (en-us-x-iom-local)". */
    fun defaultLabel(base: String, defaultVoiceName: String?): String =
        if (defaultVoiceName.isNullOrBlank()) base else "$base ($defaultVoiceName)"
}

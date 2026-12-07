package app.wakelark.stt

import java.util.Locale

/**
 * The language for recognition and speech: the phone's own (Locale.getDefault()), en-US when the
 * phone reports none. No setting (v54: it was fixed to en-US, so a phone set to another language got
 * a recognizer and voice that did not match). Pure Kotlin.
 */
object SpeechLocale {
    val FALLBACK: Locale = Locale.US

    fun resolve(phone: Locale? = Locale.getDefault()): Locale =
        if (phone == null || phone.language.isBlank() || phone.language == "und") FALLBACK else phone

    /** The value for RecognizerIntent.EXTRA_LANGUAGE, e.g. "en-US" or "de-DE". */
    fun tag(phone: Locale? = Locale.getDefault()): String = resolve(phone).toLanguageTag()

    /** True when [voice] speaks the resolved language (and its region, when the phone has one). */
    fun voiceMatches(voiceLanguage: String, voiceCountry: String, phone: Locale? = Locale.getDefault()): Boolean {
        val l = resolve(phone)
        return voiceLanguage == l.language && (l.country.isBlank() || voiceCountry == l.country)
    }
}

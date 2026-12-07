package app.wakelark.settings

import java.util.Locale

/**
 * The two presentation choices that change how the assistant's words are written and spoken:
 * 12 or 24 hour time, and metric or imperial units. Each setting is "system" by default, which
 * means the phone's own choice, resolved on the phone before anything is sent. Pure Kotlin;
 * the Android lookups ([android.text.format.DateFormat.is24HourFormat], the locale's measurement
 * system) are passed in, so the rules have unit tests.
 *
 * The server receives both in one request header, `x-prefs`, as `time=12h|24h;units=metric|imperial`, followed
 * by the reply length (`length=brief|short|medium|long|very_long|podcast`, settings/ReplyLength).
 */
object SpeechPrefs {
    const val SYSTEM = "system"
    const val TIME_12 = "12h"
    const val TIME_24 = "24h"
    const val METRIC = "metric"
    const val IMPERIAL = "imperial"

    const val HEADER = "x-prefs"

    /** True for a 24 hour clock: the setting if it says so, otherwise the phone's. */
    fun use24h(pref: String?, systemIs24: Boolean): Boolean = when (pref) {
        TIME_12 -> false
        TIME_24 -> true
        else -> systemIs24
    }

    /** "metric" or "imperial": the setting if it says so, otherwise the phone's. */
    fun units(pref: String?, systemUnits: String): String = when (pref) {
        METRIC -> METRIC
        IMPERIAL -> IMPERIAL
        else -> if (systemUnits == IMPERIAL) IMPERIAL else METRIC
    }

    /**
     * What the phone's locale uses for distance: the few regions that drive in miles read
     * as imperial, everything else as metric. Used when the platform does not say.
     */
    fun unitsForLocale(locale: Locale): String =
        if (locale.country.uppercase(Locale.ROOT) in IMPERIAL_REGIONS) IMPERIAL else METRIC

    private val IMPERIAL_REGIONS = setOf("US", "LR", "MM", "GB")

    /** The measurement-system name Android reports ("us", "uk", "metric") as metric or imperial. */
    fun unitsForSystemName(name: String?): String? = when (name?.lowercase(Locale.ROOT)) {
        "us", "uk" -> IMPERIAL
        "metric" -> METRIC
        else -> null
    }

    /** Header value, e.g. `time=12h;units=imperial;length=brief`. [length] is a [ReplyLength] id; unknown reads as the default. */
    fun header(use24h: Boolean, units: String, length: String = ReplyLength.DEFAULT.id): String =
        "time=${if (use24h) TIME_24 else TIME_12};units=${if (units == IMPERIAL) IMPERIAL else METRIC};${ReplyLength.header(ReplyLength.fromId(length))}"

    fun cleanTime(raw: String?): String = if (raw == TIME_12 || raw == TIME_24) raw else SYSTEM
    fun cleanUnits(raw: String?): String = if (raw == METRIC || raw == IMPERIAL) raw else SYSTEM
}

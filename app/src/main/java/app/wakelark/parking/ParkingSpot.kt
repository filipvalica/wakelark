package app.wakelark.parking

import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Where the car was left, kept only on the phone (Settings storage, encrypted where the phone
 * supports it), and the arithmetic for "where did I park?". Pure Kotlin so the distance,
 * direction and wording have unit tests; [ParkingManager] takes the fixes.
 *
 * [accuracyM] is the fix's own estimate (68% radius), null when the provider gave none (never 0:
 * that would be spoken as "within 5 meters"); [headingDeg] is which way the phone was
 * facing when it was saved, null when the phone has no compass or it did not answer in time.
 */
data class ParkingSpot(
    val lat: Double,
    val lon: Double,
    val accuracyM: Float?,
    val savedAtMs: Long,
    val headingDeg: Float? = null,
    val photoUri: String? = null,
) {
    /** One line for storage: no JSON, so the encoding is testable without Android. */
    fun encode(): String = listOf(
        lat.toString(), lon.toString(), accuracyM?.toString().orEmpty(), savedAtMs.toString(),
        headingDeg?.toString().orEmpty(), photoUri.orEmpty(),
    ).joinToString("|")

    companion object {
        private const val EARTH_M = 6_371_000.0
        private const val UNKNOWN_ACCURACY_M = 25f

        /** Null for a missing or damaged entry, which reads as "nothing saved". */
        fun decode(s: String?): ParkingSpot? {
            if (s.isNullOrBlank()) return null
            // The photo URI is last and may itself hold a "|" in theory: split at most six ways.
            val p = s.split("|", limit = 6)
            if (p.size < 4) return null
            return try {
                ParkingSpot(
                    lat = p[0].toDouble(), lon = p[1].toDouble(), accuracyM = p[2].takeIf { it.isNotEmpty() }?.toFloat(), savedAtMs = p[3].toLong(),
                    headingDeg = p.getOrNull(4)?.takeIf { it.isNotEmpty() }?.toFloat(),
                    photoUri = p.getOrNull(5)?.takeIf { it.isNotEmpty() },
                ).takeIf { it.lat in -90.0..90.0 && it.lon in -180.0..180.0 }
            } catch (_: NumberFormatException) { null }
        }

        /** Great-circle distance in metres. */
        fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
            val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
            val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
            return 2 * EARTH_M * atan2(sqrt(a), sqrt(1 - a))
        }

        /** Initial bearing from the first point to the second, 0..360 with 0 north. */
        fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2); val dl = Math.toRadians(lon2 - lon1)
            val y = sin(dl) * cos(p2)
            val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
            return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
        }

        private val POINTS = listOf("north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest")

        /** Eight compass points: "roughly which direction" is all a phone fix supports at walking range. */
        fun compass(deg: Double): String = POINTS[(((deg % 360 + 360) % 360 + 22.5) / 45.0).toInt() % 8]

        /** Countries that give walking distances in feet and miles. */
        fun usesFeet(locale: Locale = Locale.getDefault()) = locale.country in setOf("US", "LR", "MM")

        /** "about 80 meters", "about 300 feet", "about 1.2 miles". Rounded, since the fixes are not precise. */
        fun spokenDistance(m: Double, feet: Boolean): String {
            if (feet) {
                val ft = m * 3.28084
                return when {
                    ft < 1000 -> "about ${roundTo(ft, if (ft < 200) 10 else 50)} feet"
                    else -> "about ${oneDecimal(m / 1609.344)} miles"
                }
            }
            return when {
                m < 1000 -> "about ${roundTo(m, if (m < 100) 5 else 10)} meters"
                else -> "about ${oneDecimal(m / 1000.0)} kilometers"
            }
        }

        /**
         * What the phone says after saving. "To within X" only with a real accuracy; a fix older
         * than a minute (a last-known fallback, e.g. in a car park) says how old it is.
         */
        fun savedLine(accuracyM: Float?, fixAgeMs: Long, feet: Boolean): String {
            val within = accuracyM?.let { " to within ${spokenDistance(it.toDouble(), feet)}" }.orEmpty()
            val old = if (fixAgeMs >= 60_000L) ", using a location from ${ago(fixAgeMs)}" else ""
            return "Saved where you parked$within$old."
        }

        /** "just now", "12 minutes ago", "2 hours ago", "yesterday", "3 days ago". */
        fun ago(ms: Long): String {
            val min = (ms.coerceAtLeast(0L) / 60_000L)
            return when {
                min < 1 -> "just now"
                min == 1L -> "a minute ago"
                min < 60 -> "$min minutes ago"
                min < 120 -> "an hour ago"
                min < 24 * 60 -> "${min / 60} hours ago"
                min < 48 * 60 -> "yesterday"
                else -> "${min / (24 * 60)} days ago"
            }
        }

        private fun roundTo(v: Double, step: Int): Long = ((v / step).roundToLong() * step).coerceAtLeast(step.toLong())
        private fun oneDecimal(v: Double) = String.format(Locale.US, "%.1f", v).removeSuffix(".0")
    }

    /** "You parked 12 minutes ago." */
    fun parkedLine(nowMs: Long): String = "You parked ${ago(nowMs - savedAtMs)}."

    /**
     * The spoken answer to "where did I park?" from [here] (lat, lon, accuracy), or from
     * nowhere when no fix came in time. Inside the two fixes' error the car is "right around
     * here": a direction there would be noise.
     */
    fun describe(here: Triple<Double, Double, Float?>?, nowMs: Long, feet: Boolean): String {
        val whenSaid = parkedLine(nowMs)
        if (here == null) return "$whenSaid I couldn't get your location just now."
        val d = distanceM(here.first, here.second, lat, lon)
        // An unknown accuracy counts as a modest 25 m, so a direction is not given inside plausible error.
        val slack = ((here.third ?: UNKNOWN_ACCURACY_M) + (accuracyM ?: UNKNOWN_ACCURACY_M)).toDouble().coerceAtLeast(15.0)
        if (d <= slack) return "Your car is right around here. $whenSaid"
        val dir = compass(bearingDeg(here.first, here.second, lat, lon))
        return "Your car is ${spokenDistance(d, feet)} $dir. $whenSaid"
    }
}

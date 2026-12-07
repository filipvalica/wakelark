package app.wakelark.location

import java.util.Locale

/**
 * "Location for the assistant": what the assistant may know about where the user is. Stored by [id].
 * Replaces the old on/off switch "Share my location with the assistant" ([migrate]).
 */
enum class LocationMode(val id: String) {
    /** A fix rides only with requests that depend on place (weather, nearest X). */
    SEND("send"),
    /** The phone asks aloud before it sends a fix for such a request. */
    ASK("ask"),
    /** Nothing is sent; a request that needs a place gets a question for one. */
    NONE("none"),
    /** A place picked on a map is supplied with every request. */
    FIXED("fixed");

    companion object {
        /** The phone keeps a fix fresh in the background (LocationSharer) in Send and Ask modes once location is allowed. */
        fun refreshesInBackground(mode: LocationMode, permitted: Boolean): Boolean = permitted && (mode == SEND || mode == ASK)

        const val BACKGROUND_NOTE = "refreshing in the background"

        fun fromId(id: String?): LocationMode? = entries.firstOrNull { it.id == id }

        /**
         * The mode to use now. A stored mode wins; otherwise the old switch decides (on = send when
         * needed, off = no access), and with neither stored the default is no access: location
         * leaves the phone only after a choice.
         */
        fun migrate(storedMode: String?, oldSwitch: Boolean?): LocationMode =
            fromId(storedMode) ?: if (oldSwitch == true) SEND else NONE
    }
}

/** A place picked on the map: where "fixed place" mode points, and the short name spoken for it. */
data class FixedPlace(val lat: Double, val lon: Double, val label: String) {
    val coordinates: String get() = String.format(Locale.US, "%.5f,%.5f", lat, lon)

    companion object {
        fun isValid(lat: Double, lon: Double) = lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

        /** The header-safe name: letters, digits and a few marks, 40 characters; blank becomes "Fixed place". */
        fun cleanLabel(raw: String?): String {
            val s = (raw ?: "").replace(Regex("[^A-Za-z0-9 ,.'\\-]"), "").trim().replace(Regex("\\s+"), " ").take(40).trim()
            return s.ifEmpty { "Fixed place" }
        }

        /** The place for stored values, or null when none was picked or the numbers are not a place. */
        fun of(lat: Double?, lon: Double?, label: String?): FixedPlace? =
            if (lat != null && lon != null && isValid(lat, lon) && !PickerStart.isNullIsland(lat, lon)) FixedPlace(lat, lon, cleanLabel(label)) else null
    }
}

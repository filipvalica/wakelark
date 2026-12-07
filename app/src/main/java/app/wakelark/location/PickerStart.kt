package app.wakelark.location

/**
 * Where the map picker opens and where its pin starts. Never 0,0 (a point in the ocean off Africa, what an
 * unset value reads as) and never nowhere: the saved place if there is one, else the phone's current fix, else
 * the middle of the map (the lower 48), so the pin is always somewhere a person can drag from.
 * Pure; [PlacePickerActivity] reads the saved place and the last known fix and builds the page URL from this.
 */
data class PickerStart(val lat: Double, val lon: Double, val zoom: Int, val label: String, val source: Source) {
    enum class Source { SAVED, FIX, MAP_CENTRE }

    /** The query string for assets/picker/place_picker.html: the page always places the pin at lat,lon. */
    fun query(): String = "?lat=$lat&lon=$lon&zoom=$zoom&label=" + java.net.URLEncoder.encode(label, "UTF-8")

    companion object {
        const val CENTRE_LAT = 39.5
        const val CENTRE_LON = -98.35
        const val CENTRE_ZOOM = 4

        /** Null Island and its neighbourhood: a zero fix from a provider that has none, not a place anyone lives. */
        fun isNullIsland(lat: Double, lon: Double) = kotlin.math.abs(lat) < 0.01 && kotlin.math.abs(lon) < 0.01

        private fun usable(lat: Double?, lon: Double?) = lat != null && lon != null && FixedPlace.isValid(lat, lon) && !isNullIsland(lat, lon)

        fun of(saved: FixedPlace?, fixLat: Double?, fixLon: Double?): PickerStart = when {
            saved != null && usable(saved.lat, saved.lon) -> PickerStart(saved.lat, saved.lon, 13, saved.label, Source.SAVED)
            usable(fixLat, fixLon) -> PickerStart(fixLat!!, fixLon!!, 14, "", Source.FIX)
            else -> PickerStart(CENTRE_LAT, CENTRE_LON, CENTRE_ZOOM, "", Source.MAP_CENTRE)
        }
    }
}

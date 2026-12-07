package app.wakelark.location

/**
 * The name the map picker shows for a point, from geocoder address parts. The most local named place
 * wins (a suburb or town inside a big city), then the state; a searched zip code is kept on the end so
 * "62701" does not read as the whole city. Pass [query] only for a search result; a tapped point is named
 * from its own address parts so it never keeps the last search's zip.
 */
object PlaceLabel {
    private val ZIP = Regex("^\\d{5}(-\\d{4})?$")

    fun isZip(query: String?): Boolean = query != null && ZIP.matches(query.trim())

    fun of(subLocality: String?, locality: String?, subAdmin: String?, admin: String?, postal: String?, query: String? = null): String {
        val local = listOf(subLocality, locality, subAdmin).firstOrNull { !it.isNullOrBlank() }?.trim()
        val parts = listOfNotNull(local, admin?.trim()?.takeIf { it.isNotEmpty() && it != local })
        val zip = query?.trim()?.takeIf { isZip(it) } ?: ""
        return (parts.joinToString(", ") + if (zip.isNotEmpty()) " $zip" else "").trim()
    }
}

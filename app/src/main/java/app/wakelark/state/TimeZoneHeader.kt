package app.wakelark.state

/**
 * The `x-timezone` request header: the phone's IANA zone id ("America/Chicago"), so the server
 * stamps each turn with the phone's local time. A zone id is ASCII; anything else, or an id the server
 * could not read, is not sent and the server falls back to its own clock.
 */
object TimeZoneHeader {
    private val ID = Regex("^[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z0-9_+-]+){0,2}$")

    /** [id] when it looks like a zone id, else null (no header). */
    fun clean(id: String?): String? = id?.trim()?.takeIf { it.length <= 40 && ID.matches(it) }

    fun value(): String? = clean(try { java.util.TimeZone.getDefault().id } catch (e: Exception) { null })
}

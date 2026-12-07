package app.wakelark.location

import java.util.Locale

/**
 * The `x-location` request header, attached when [LocationResolver.headers] allows it (Send mode, Ask mode
 * after a yes, or the fixed place): `lat,lon;acc=<meters>;age=<seconds>` plus `;hdg=<degrees>` and `;spd=<m/s>` when the phone
 * knows them. Built from a cached fix no older than [MAX_AGE_MS]; with no usable fix there is
 * no header at all. Pure, so the format and the limits are tested; [LocationSharer] gets fixes.
 */
object LocationHeader {
    const val HEADER = "x-location"
    /** A fix older than this is not where the user is now. */
    const val MAX_AGE_MS = 2 * 60_000L
    /** Background refresh period while voice mode is armed: a fix is always younger than the limit when asked for. */
    const val REFRESH_MS = 60_000L

    /** One fix: position, its own accuracy, and when it was taken (SystemClock.elapsedRealtime). */
    data class Sample(
        val lat: Double,
        val lon: Double,
        val accuracyM: Float?,
        val takenAtMs: Long,
        val headingDeg: Float? = null,
        val speedMps: Float? = null,
    )

    private fun fmt(v: Double) = String.format(Locale.US, "%.5f", v)

    /** True when [format] would produce a header: the fix exists, is valid and is young enough. */
    fun isFresh(s: Sample?, nowMs: Long): Boolean = format(s, nowMs) != null

    /** The header value for [s] at [nowMs] (same clock as takenAtMs), or null when it is missing, invalid or too old. */
    fun format(s: Sample?, nowMs: Long): String? {
        if (s == null) return null
        if (!s.lat.isFinite() || !s.lon.isFinite() || s.lat !in -90.0..90.0 || s.lon !in -180.0..180.0) return null
        val ageMs = nowMs - s.takenAtMs
        if (ageMs < 0 || ageMs > MAX_AGE_MS) return null
        val sb = StringBuilder("${fmt(s.lat)},${fmt(s.lon)}")
        s.accuracyM?.takeIf { it.isFinite() && it > 0f && it < 100_000f }?.let { sb.append(";acc=").append(Math.round(it)) }
        sb.append(";age=").append(ageMs / 1000L)
        s.headingDeg?.takeIf { it.isFinite() && it in 0f..360f }?.let { sb.append(";hdg=").append(Math.round(it)) }
        s.speedMps?.takeIf { it.isFinite() && it in 0f..120f }?.let { sb.append(";spd=").append(String.format(Locale.US, "%.1f", it)) }
        return sb.toString()
    }
}

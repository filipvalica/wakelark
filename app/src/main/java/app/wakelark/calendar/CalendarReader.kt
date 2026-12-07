package app.wakelark.calendar

import android.Manifest
import android.content.Context
import android.provider.CalendarContract
import app.wakelark.setup.AppPermissions
import app.wakelark.util.AppLogger
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** Reads the phone's calendar instances for a spoken question. Needs READ_CALENDAR (asked just in time). */
object CalendarReader {
    private const val TAG = "CalendarReader"
    private const val NEXT_WINDOW_DAYS = 7L

    fun hasPermission(context: Context) = AppPermissions.granted(context, Manifest.permission.READ_CALENDAR)

    /** The events for [cmd] without those whose notes contain [exclude] (counted in the result), or null when the calendar could not be read. */
    fun read(context: Context, cmd: CalendarCommand, exclude: String = "", zone: ZoneId = ZoneId.systemDefault(), now: Long = System.currentTimeMillis()): CalendarRead? {
        val today = LocalDate.now(zone)
        val (from, to) = when (cmd) {
            CalendarCommand.TODAY -> today.atStartOfDay(zone).toInstant().toEpochMilli() to today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            CalendarCommand.TOMORROW -> today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() to today.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
            CalendarCommand.NEXT -> now to today.plusDays(NEXT_WINDOW_DAYS).atStartOfDay(zone).toInstant().toEpochMilli()
        }
        val out = ArrayList<CalendarEvent>()
        val excludedStarts = ArrayList<Long>()
        try {
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
                android.content.ContentUris.appendId(it, from)
                android.content.ContentUris.appendId(it, to)
            }.build()
            val proj = arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.SELF_ATTENDEE_STATUS, CalendarContract.Instances.DESCRIPTION)
            context.contentResolver.query(uri, proj, null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
                while (c.moveToNext()) {
                    if (c.getInt(3) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                    val allDay = c.getInt(2) == 1
                    val begin = c.getLong(1)
                    // An all-day event is stored at UTC midnight: it belongs to the day of that date, not of the zone's window.
                    if (allDay) {
                        val d = java.time.Instant.ofEpochMilli(begin).atZone(ZoneOffset.UTC).toLocalDate()
                        val wanted = when (cmd) { CalendarCommand.TOMORROW -> today.plusDays(1); else -> today }
                        // "Next meeting" is a timed event: an all-day one sorts at UTC midnight and would always win.
                        if (cmd == CalendarCommand.NEXT || d != wanted) continue
                    } else if (cmd == CalendarCommand.NEXT && begin < now) continue
                    if (CalendarFilter.excludes(c.getString(4), exclude)) { excludedStarts += begin; continue }
                    out += CalendarEvent(c.getString(0).orEmpty(), begin, allDay)
                }
            }
        } catch (e: SecurityException) {
            AppLogger.w(TAG, "calendar permission lost: ${e.message}"); return null
        } catch (e: Exception) {
            AppLogger.w(TAG, "calendar read failed: ${e.message}"); return null
        }
        // Timed events first by start; all-day ones lead the list, as they do in a calendar.
        val sorted = out.sortedWith(compareBy({ !it.allDay }, { it.startMs })).let { if (cmd == CalendarCommand.NEXT) it.sortedBy { e -> e.startMs }.take(1) else it }
        return CalendarRead(sorted, CalendarFilter.leftOutCount(cmd == CalendarCommand.NEXT, sorted, excludedStarts))
    }
}

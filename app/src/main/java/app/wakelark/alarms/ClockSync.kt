package app.wakelark.alarms

import android.content.Context
import app.wakelark.timers.TimerManager
import app.wakelark.util.AppLogger
import org.json.JSONArray
import org.json.JSONObject

/**
 * One-off migration: forgets alarms queued for the Clock app by earlier versions. Nothing is queued now because Android
 * cannot delete a Clock alarm.
 *
 * An entry still queued by an older version is forgotten WITHOUT being added to Clock,
 * and its alarm stays where it is, as an own alarm in [TimerManager] (the queue was only ever a to-do list).
 * The pure part ([PendingClockAlarms]) is table-tested.
 */
object PendingClockAlarms {
    data class Entry(val timerId: Int, val hour: Int, val minute: Int, val label: String?, val ringsAtMs: Long)

    fun toJson(entries: List<Entry>): String = JSONArray().also { a ->
        entries.forEach { e ->
            a.put(JSONObject().put("id", e.timerId).put("h", e.hour).put("m", e.minute).put("at", e.ringsAtMs).also { o -> e.label?.let { o.put("label", it) } })
        }
    }.toString()

    fun parse(raw: String?): List<Entry> = try {
        val a = JSONArray(raw ?: "[]")
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Entry(o.getInt("id"), o.getInt("h"), o.getInt("m"), if (o.has("label")) o.getString("label") else null, o.getLong("at"))
        }
    } catch (e: Exception) { emptyList() }

    /** [stay]: queued entries whose own alarm still exists and has not rung (it stays an own alarm); [gone]: the rest. */
    class Migration(val stay: List<Entry>, val gone: List<Entry>)

    /**
     * [live]: Wakelark's own alarms now as (timer id, rings at). The id is reused, so the time must match too.
     * Nothing is ever added to the Clock app: every entry is forgotten either way, the split is for the log.
     */
    fun migrate(entries: List<Entry>, live: List<Pair<Int, Long>>, nowMs: Long): Migration {
        val (stay, gone) = entries.partition { e -> e.ringsAtMs > nowMs && live.any { it.first == e.timerId && kotlin.math.abs(it.second - e.ringsAtMs) < 1000L } }
        return Migration(stay, gone)
    }
}

object ClockSync {
    private const val TAG = "ClockSync"
    private const val PREFS = "clock_sync"
    private const val KEY = "pending"

    /** Empties the old queue without touching the Clock app; returns how many alarms stay as Wakelark's own. Safe to run on every start. */
    fun migrate(context: Context): Int = try {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val pending = PendingClockAlarms.parse(prefs.getString(KEY, null))
        if (pending.isEmpty()) 0 else {
            val live = TimerManager.list(context).filter { it.alarm }.map { it.id to it.endsAt }
            val m = PendingClockAlarms.migrate(pending, live, System.currentTimeMillis())
            prefs.edit().remove(KEY).apply()
            AppLogger.i(TAG, "alarm queue for the Clock app dropped: ${m.stay.size} alarm(s) stay in Wakelark, ${m.gone.size} already gone")
            m.stay.size
        }
    } catch (e: Exception) {
        AppLogger.w(TAG, "migrate failed: ${e.message}")
        0
    }
}

package app.wakelark.alarms

import app.wakelark.timers.ReminderCommand
import app.wakelark.timers.StopwatchManager
import app.wakelark.timers.TimerManager
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The rows of the Alarms & timers screen (ui/AlarmsTimersActivity), built without Android so they can be table-tested.
 * Only what Wakelark holds itself: its alarms, timers, reminders (kept by [TimerManager] too) and the one stopwatch.
 * Never an alarm or timer from another app, and no row for the phone's next alarm.
 */
object AlarmsList {
    enum class Kind { ALARM, TIMER, REMINDER, STOPWATCH }

    /**
     * [key]: stable across refreshes ("alarm:3", "stopwatch"), so the screen updates a row's [detail] in place.
     * [title]: the label, or the kind's plain name. [detail]: when it rings, or the time left / elapsed (changes every second).
     * [timerId]: the [TimerManager] id, null for the stopwatch. [running]: a stopwatch that is counting (it can be stopped).
     */
    data class Row(val key: String, val kind: Kind, val timerId: Int?, val title: String, val detail: String, val running: Boolean = false)

    /** "12:34" under an hour, "1:02:03" from an hour; never negative. */
    fun clockFace(ms: Long): String {
        val total = (ms.coerceAtLeast(0L) + 999L) / 1000L
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** Elapsed time is rounded down to the whole second ("0:00" at the start, not "0:01"), unlike clockFace's round-up for time left. */
    private fun elapsedFace(ms: Long): String = clockFace(ms.coerceAtLeast(0L) - ms.coerceAtLeast(0L) % 1000L)

    fun rows(timers: List<TimerManager.Timer>, stopwatch: StopwatchManager.State, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): List<Row> {
        val now = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(nowMs), zone)
        val out = mutableListOf<Row>()
        stopwatchRow(stopwatch, nowMs)?.let { out += it }
        for (t in timers.sortedBy { it.endsAt }) {
            val at = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(t.endsAt), zone)
            out += when {
                t.alarm -> Row("alarm:${t.id}", Kind.ALARM, t.id, t.label ?: "Alarm", AlarmTime.listed(at, now))
                t.remind -> Row("reminder:${t.id}", Kind.REMINDER, t.id, t.label?.let { "Reminder: $it" } ?: "Reminder", AlarmTime.listed(at, now))
                else -> Row("timer:${t.id}", Kind.TIMER, t.id, t.label ?: "Timer ${t.id}", "${clockFace(t.endsAt - nowMs)} left")
            }
        }
        return out
    }

    private fun stopwatchRow(s: StopwatchManager.State, nowMs: Long): Row? {
        val e = s.elapsed(nowMs)
        val laps = if (s.laps.isEmpty()) "" else ", ${s.laps.size} lap${if (s.laps.size == 1) "" else "s"}"
        return when {
            s.running && !s.expired(nowMs) -> Row("stopwatch", Kind.STOPWATCH, null, "Stopwatch", elapsedFace(e) + laps, running = true)
            s.stoppedElapsedMs != null || s.expired(nowMs) -> Row("stopwatch", Kind.STOPWATCH, null, "Stopwatch", "Stopped at ${elapsedFace(e)}$laps")
            else -> null
        }
    }

    const val EMPTY_LINE = "No alarms or timers"

    /** The spoken name of a row, for the delete confirmation and the accessibility label. */
    fun deleteDescription(row: Row): String = when (row.kind) {
        Kind.ALARM -> "Delete alarm ${row.title}, ${row.detail}"
        Kind.TIMER -> "Delete timer ${row.title}"
        Kind.REMINDER -> "Delete ${row.title.replaceFirstChar { it.lowercase() }}, ${row.detail}"
        Kind.STOPWATCH -> "Clear the stopwatch"
    }
}

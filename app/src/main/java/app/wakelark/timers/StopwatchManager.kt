package app.wakelark.timers

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.wakelark.ui.MainActivity
import app.wakelark.util.AppLogger

/**
 * One stopwatch, counting up from wall-clock time kept in preferences, so it survives an app
 * restart. It stops itself at [StopwatchCommand.MAX_MS]: every read clamps to a day, and an
 * alarm at that moment takes the notification down and marks it stopped.
 */
object StopwatchManager {
    private const val TAG = "Stopwatch"
    private const val PREFS = "stopwatch"
    private const val NOTIFICATION_ID = 6999
    const val ACTION_LIMIT = "app.wakelark.STOPWATCH_LIMIT"
    const val ACTION_STOP = "app.wakelark.STOPWATCH_STOP"
    const val ACTION_LAP = "app.wakelark.STOPWATCH_LAP"

    /** [startedAt] wall-clock ms while running; [stoppedElapsedMs] the elapsed time it stopped at, once stopped. */
    data class State(val startedAt: Long? = null, val laps: List<Long> = emptyList(), val stoppedElapsedMs: Long? = null) {
        val running get() = startedAt != null
        fun elapsed(now: Long) = startedAt?.let { (now - it).coerceIn(0, StopwatchCommand.MAX_MS) } ?: stoppedElapsedMs ?: 0L
        fun expired(now: Long) = startedAt != null && now - startedAt >= StopwatchCommand.MAX_MS
    }

    /** The new state and what to say. Pure, for tests. */
    fun apply(s0: State, cmd: StopwatchCommand, now: Long): Pair<State, String> {
        // A stopwatch past a day already stopped itself, whether or not the alarm ran.
        val s = if (s0.expired(now)) State(stoppedElapsedMs = StopwatchCommand.MAX_MS, laps = s0.laps) else s0
        val limitNote = "It stopped itself after 24 hours."
        fun t(ms: Long) = StopwatchCommand.spoken(ms)
        return when (cmd) {
            StopwatchCommand.START ->
                if (s.running) s to "The stopwatch is already running: ${t(s.elapsed(now))}. Say reset the stopwatch to start over."
                else State(startedAt = now) to "Stopwatch started."
            StopwatchCommand.RESET ->
                State(startedAt = now) to (if (s.running) "Stopwatch reset from ${t(s.elapsed(now))}. Started again." else "Stopwatch started.")
            StopwatchCommand.CLEAR ->
                State() to (if (s.startedAt != null || s.stoppedElapsedMs != null) "Stopwatch cleared." else "There is no stopwatch to clear.")
            StopwatchCommand.LAP -> {
                if (!s.running) return s to "The stopwatch isn't running."
                val e = s.elapsed(now)
                val lap = e - (s.laps.lastOrNull() ?: 0L)
                val n = s.laps.size + 1
                s.copy(laps = s.laps + e) to (if (n == 1) "Lap 1: ${t(lap)}." else "Lap $n: ${t(lap)}. Total ${t(e)}.")
            }
            StopwatchCommand.QUERY -> when {
                s.running -> s to "${t(s.elapsed(now)).replaceFirstChar { it.uppercase() }} on the stopwatch."
                s0.expired(now) -> s to limitNote
                s.stoppedElapsedMs != null -> s to "The stopwatch stopped at ${t(s.stoppedElapsedMs)}."
                else -> s to "The stopwatch isn't running."
            }
            StopwatchCommand.STOP -> when {
                s.running -> {
                    val e = s.elapsed(now)
                    State(stoppedElapsedMs = e, laps = s.laps) to "Stopwatch stopped at ${t(e)}." + (if (s.laps.isNotEmpty()) " ${s.laps.size + 1} laps." else "")
                }
                s0.expired(now) -> s to limitNote
                else -> s to "The stopwatch isn't running."
            }
        }
    }

    // ── Android side ───────────────────────────────────────────

    fun state(context: Context): State {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val started = p.getLong("startedAt", -1L).takeIf { it >= 0 }
        val stopped = p.getLong("stoppedAt", -1L).takeIf { it >= 0 }
        val laps = p.getString("laps", "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }
        return State(started, laps, stopped)
    }

    private fun save(context: Context, s: State) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("startedAt", s.startedAt ?: -1L)
            .putLong("stoppedAt", s.stoppedElapsedMs ?: -1L)
            .putString("laps", s.laps.joinToString(","))
            .apply()
    }

    /** Runs [cmd] and returns the spoken reply. */
    fun run(context: Context, cmd: StopwatchCommand): String {
        val before = state(context)
        val (after, reply) = apply(before, cmd, System.currentTimeMillis())
        save(context, after)
        if (after.startedAt != before.startedAt) {
            if (after.running) schedule(context, after.startedAt!!) else unschedule(context)
        }
        if (after.running) showRunning(context, after) else notifications(context).cancel(NOTIFICATION_ID)
        AppLogger.i(TAG, "$cmd -> running=${after.running} laps=${after.laps.size}")
        return reply
    }

    /** The Alarms & timers screen: forget the stopwatch (running or stopped) and take its notification down. */
    fun clear(context: Context) {
        save(context, State())
        unschedule(context)
        notifications(context).cancel(NOTIFICATION_ID)
        AppLogger.i(TAG, "cleared from the Alarms & timers screen")
    }

    /** The day limit alarm, or the notification's Stop button. */
    fun onAction(context: Context, action: String?) {
        val s = state(context)
        if (!s.running) return
        val now = System.currentTimeMillis()
        if (action == ACTION_LIMIT && !s.expired(now)) return  // a stale alarm from an earlier run
        save(context, State(stoppedElapsedMs = s.elapsed(now), laps = s.laps))
        unschedule(context)
        notifications(context).cancel(NOTIFICATION_ID)
        AppLogger.i(TAG, if (action == ACTION_LIMIT) "stopped itself after 24 hours" else "stopped from the notification")
    }

    /** After a reboot or an app restart: put the notification back, or stop it if the day is up. */
    fun restore(context: Context) {
        val s = state(context)
        if (!s.running) return
        if (s.expired(System.currentTimeMillis())) onAction(context, ACTION_LIMIT)
        else { schedule(context, s.startedAt!!); showRunning(context, s) }
    }

    private fun schedule(context: Context, startedAt: Long) {
        // Inexact is fine: every read clamps to a day anyway; this only clears the notification.
        alarms(context).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, startedAt + StopwatchCommand.MAX_MS, pending(context, ACTION_LIMIT))
    }

    private fun unschedule(context: Context) = alarms(context).cancel(pending(context, ACTION_LIMIT))

    private fun showRunning(context: Context, s: State) {
        val n = NotificationCompat.Builder(context, TimerManager.CHANNEL_RUNNING)
            .setSmallIcon(android.R.drawable.ic_menu_recent_history)
            .setContentTitle("Stopwatch")
            .setContentText(if (s.laps.isEmpty()) "Running" else "Lap ${s.laps.size + 1}")
            .setWhen(s.startedAt!!)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ))
            .addAction(0, "Lap", pending(context, ACTION_LAP))
            .addAction(0, "Stop", pending(context, ACTION_STOP))
            .build()
        notifications(context).notify(NOTIFICATION_ID, n)
    }

    private fun pending(c: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
        c, when (action) { ACTION_LIMIT -> 69_991; ACTION_LAP -> 69_993; else -> 69_992 },
        Intent(c, TimerReceiver::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun notifications(c: Context) = c.getSystemService(NotificationManager::class.java)
    private fun alarms(c: Context) = c.getSystemService(AlarmManager::class.java)
}

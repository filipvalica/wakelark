package app.wakelark.timers

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat

import app.wakelark.ui.MainActivity
import app.wakelark.util.AppLogger
import org.json.JSONArray
import org.json.JSONObject

/**
 * Phone timers: kept in preferences, fired by an exact alarm so they ring with the screen
 * off and the app in the background, and shown as a countdown notification with a Cancel
 * button. When one fires, [Hub.onFired] (set by VoiceService) speaks it into the earbuds;
 * without the service, or with voice mode off, the notification rings until dismissed.
 */
object TimerManager {
    private const val TAG = "TimerManager"
    private const val PREFS = "timers"
    private const val KEY = "list"
    const val CHANNEL_RUNNING = "timers_running"
    const val CHANNEL_DONE = "timers_done"
    const val CHANNEL_ALARM = "alarm_ringing"
    const val ACTION_FIRE = "app.wakelark.TIMER_FIRE"
    const val ACTION_CANCEL = "app.wakelark.TIMER_CANCEL"
    const val ACTION_DISMISS = "app.wakelark.TIMER_DISMISS"
    const val ACTION_SNOOZE = "app.wakelark.TIMER_SNOOZE"
    const val EXTRA_ID = "timer_id"
    const val EXTRA_LABEL = "timer_label"

    data class Timer(val id: Int, val label: String?, val endsAt: Long, val durationMs: Long, val remind: Boolean = false, val alarm: Boolean = false) {
        /** "the caulk timer" / "timer 3" (the number on its notification) / "the reminder to flip the steaks" / "the 6 AM alarm". */
        val name: String get() = when {
            alarm -> "the $clockText alarm"
            remind -> "the reminder to $label"
            label != null -> "the $label timer"
            else -> "timer $id"
        }

        /** The clock time it goes off at, as spoken. */
        val clockText: String get() = ReminderCommand.clock(ReminderCommand.toLocal(endsAt).toLocalTime())

        /** What is said when it goes off. */
        val doneLine: String get() = if (alarm) "Alarm, $clockText." + (label?.let { " $it." } ?: "") else if (remind) "Reminder: $label." else name.replaceFirstChar { it.uppercase() } + " is done."
    }

    object Hub {
        /** Returns true if the timer was announced by voice (so the notification need not ring on). */
        @Volatile var onFired: ((Timer) -> Boolean)? = null
        /** Dismiss or Cancel tapped, or a finished timer's notification swiped away (timer id). */
        @Volatile var onDismissed: ((Int) -> Unit)? = null
    }

    /** The last [list] could not read the stored timers, so an alarm that fires with no entry was lost, not cancelled. */
    @Volatile private var listUnreadable = false

    @Synchronized
    fun list(context: Context): List<Timer> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        listUnreadable = false
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Timer(o.getInt("id"), o.optString("label").ifBlank { null }, o.getLong("endsAt"), o.getLong("durationMs"), o.optBoolean("remind", false), o.optBoolean("alarm", false))
            }.sortedBy { it.endsAt }
        } catch (e: Exception) {
            AppLogger.e(TAG, "timer list unreadable — starting empty", e)
            // The next save would overwrite the damaged text: keep a copy first.
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.all.none { it.key.startsWith("list_corrupt_") && it.value == raw }) prefs.edit().putString("list_corrupt_${System.currentTimeMillis()}", raw).apply()
            listUnreadable = true
            emptyList()
        }
    }

    @Synchronized
    private fun save(context: Context, timers: List<Timer>) {
        val a = JSONArray()
        timers.forEach { t ->
            a.put(JSONObject().put("id", t.id).put("label", t.label ?: "").put("endsAt", t.endsAt).put("durationMs", t.durationMs).put("remind", t.remind).put("alarm", t.alarm))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, a.toString()).apply()
        // Every set, cancel and finish goes through here; the server's copy of the lists follows.
        app.wakelark.state.PhoneStateSync.timersChanged()
    }

    /** [alarm]: a clock-time alarm Wakelark rings itself (alarms/AlarmRunner); [label] is its message. */
    fun start(context: Context, durationMs: Long, label: String?, remind: Boolean = false, alarm: Boolean = false): Timer {
        val all = list(context)
        // Lowest free number, so "cancel timer 2" stays short and matches the notification.
        val id = generateSequence(1) { it + 1 }.first { n -> all.none { it.id == n } }
        val t = Timer(id, label, System.currentTimeMillis() + durationMs, durationMs, remind && label != null && !alarm, alarm)
        save(context, all + t)
        schedule(context, t)
        showRunning(context, t)
        AppLogger.i(TAG, "timer $id set for ${durationMs / 1000}s")
        return t
    }

    /** Timers matching [label] (all of them when null). */
    fun find(context: Context, label: String?): List<Timer> {
        val all = list(context)
        if (label == null) return all
        val want = label.lowercase()
        return all.filter { t ->
            val l = t.label?.lowercase()
            (l != null && (l.contains(want) || want.contains(l))) || TimerCommand.spoken(t.durationMs).contains(want)
        }
    }

    /**
     * Whether a ringing alarm can be heard: notifications are allowed for the app and neither its "Timer done" nor its
     * "Alarm ringing" channel is switched off. An alarm rings as that notification (alarm sound, insistent), so without it the alarm is set and silent.
     */
    fun canRing(context: Context): Boolean = try {
        val nm = notifications(context)
        nm.areNotificationsEnabled() && listOf(CHANNEL_DONE, CHANNEL_ALARM).all { (nm.getNotificationChannel(it)?.importance ?: NotificationManager.IMPORTANCE_HIGH) != NotificationManager.IMPORTANCE_NONE }
    } catch (e: Exception) {
        AppLogger.w(TAG, "canRing could not check: ${e.javaClass.simpleName}")
        false
    }

    /**
     * Whether the ringing screen (Snooze and Stop) may open over the lock screen. From Android 14 the user can switch
     * "full screen alerts" off for an app; the alarm then only rings and posts its notification (2026-11-18 v69 test card).
     */
    /** Timers ring on time in Doze only with the exact-alarm grant; clock-time alarms (setAlarmClock) never need it. */
    fun canRingOnTime(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager(context).canScheduleExactAlarms()

    fun canShowRingScreen(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || try { notifications(context).canUseFullScreenIntent() } catch (e: Exception) { true }

    /** "Snooze" on a ringing alarm: this ring stops and the same alarm (same label) is set again Snooze length later (Settings). */
    fun snooze(context: Context, id: Int, label: String?): Timer {
        dismissDone(context, id)
        val minutes = app.wakelark.settings.SettingsManager.getInstance(context).getSnoozeMinutes()
        val t = start(context, minutes * 60_000L, label, alarm = true)
        AppLogger.i(TAG, "alarm $id snoozed: alarm ${t.id} in $minutes min")
        return t
    }

    fun cancel(context: Context, t: Timer) {
        save(context, list(context).filter { it.id != t.id })
        alarmManager(context).cancel(firePending(context, t.id))
        notifications(context).cancel(notificationId(t.id))
        ringingAlarms.remove(t.id)
        AppLogger.i(TAG, "timer ${t.id} cancelled")
    }

    /** After a reboot or an app restart: alarms do not survive a reboot. Past-due ones fire now. */
    fun rescheduleAll(context: Context) {
        list(context).forEach { schedule(context, it); showRunning(context, it) }
    }

    private fun schedule(context: Context, t: Timer) {
        val am = alarmManager(context)
        val pi = firePending(context, t.id)
        if (t.alarm) {
            // A clock-time alarm is an alarm clock: exempt from Doze and from the exact-alarm grant, shown in
            // the status bar as the phone's next alarm. The ring itself is the "Timer done" notification (alarm
            // usage sound, insistent, heads-up, full-screen intent, Snooze and Dismiss buttons).
            am.setAlarmClock(AlarmManager.AlarmClockInfo(t.endsAt, openApp(context)), pi)
            return
        }
        if (canRingOnTime(context)) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t.endsAt, pi)
        } else {
            // Without the exact-alarm grant Android may hold it for a few minutes in Doze.
            AppLogger.w(TAG, "exact alarms not allowed — timer ${t.id} may ring late")
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t.endsAt, pi)
        }
    }

    /** Called by [TimerReceiver] when the alarm goes off. */
    internal fun fire(context: Context, id: Int) {
        val timers = list(context)
        val t = timers.firstOrNull { it.id == id } ?: run {
            // The stored list was unreadable: the alarm still went off, so say so rather than nothing.
            if (listUnreadable) showDone(context, Timer(id, null, System.currentTimeMillis(), 0L), insistent = true)
            return
        }
        save(context, timers.filter { it.id != id })
        AppLogger.i(TAG, "timer $id done")
        // An alarm is not announced into the earbuds: it rings the notification until it is dismissed.
        val spoken = try { !t.alarm && Hub.onFired?.invoke(t) == true } catch (e: Exception) {
            AppLogger.e(TAG, "voice announcement failed", e); false
        }
        // Drive 2026-10-30: the 1 pm reminder fired with voice mode off and was missed; nothing
        // in the log said whether it rang or how loud the alarm stream was.
        if (!spoken) {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            val nm = notifications(context)
            AppLogger.i(TAG, "timer $id ringing (${if (t.alarm) "alarm" else "not spoken"}): alarm volume ${am.getStreamVolume(android.media.AudioManager.STREAM_ALARM)}/" +
                "${am.getStreamMaxVolume(android.media.AudioManager.STREAM_ALARM)}, ringer mode ${am.ringerMode}, dnd filter ${nm.currentInterruptionFilter}")
        }
        if (t.alarm) {
            ringingAlarms.add(t.id); app.wakelark.alarms.AlarmRinger.start(context, t.id)
            AppLogger.i(TAG, "alarm ${t.id} ring screen: ${if (canShowRingScreen(context)) "full-screen intent allowed" else "full screen alerts are OFF for the app, so only the notification shows"}")
        }
        showDone(context, t, insistent = !spoken)
        if (t.alarm) openRingScreenIfInUse(context, t)
    }

    /**
     * Android opens the full-screen intent only on a dark or locked phone; on a phone in use it shows a banner (v72 rig,
     * 2026-11-21: the owner asked for the screen to open when the alarm triggers). Then the app opens the ring screen
     * itself, where Android lets it (Wakelark in front, or the overlay or screen-reading permission).
     */
    private fun openRingScreenIfInUse(c: Context, t: Timer) {
        val inUse = c.getSystemService(android.os.PowerManager::class.java).isInteractive &&
            !c.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        if (!inUse) return
        if (!app.wakelark.navigation.ActivityStarter.canOpenNow(c)) {
            AppLogger.i(TAG, "alarm ${t.id}: phone in use and Android lets the app open no screen now, so the banner shows")
            return
        }
        try {
            app.wakelark.navigation.ActivityStarter.start(c, ringIntent(c, t))
            AppLogger.i(TAG, "alarm ${t.id} ring screen opened by the app (phone in use)")
        } catch (e: Exception) { AppLogger.e(TAG, "alarm ${t.id}: could not open the ring screen", e) }
    }

    /** Spoken announcements went unanswered: ring the notification until it is dismissed. */
    fun ringUntilDismissed(context: Context, t: Timer) = showDone(context, t, insistent = true)

    fun dismissDone(context: Context, id: Int) {
        ringingAlarms.remove(id)
        app.wakelark.alarms.AlarmRinger.stop(id)
        notifications(context).cancel(notificationId(id))
    }

    /** Alarms (alarms/AlarmRunner) ringing now: they are not spoken, so "stop" must reach them here. */
    private val ringingAlarms = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

    /** "Stop" / "got it" after an alarm rang: silences every ringing alarm. True when there was one. */
    fun silenceAlarms(context: Context): Boolean {
        // Tapping the notification cancels it without the delete intent, so only ids still posted count.
        val posted = try { notifications(context).activeNotifications.map { it.id }.toSet() } catch (e: Exception) { emptySet() }
        val ids = stillRinging(ringingAlarms, posted)
        val sounding = app.wakelark.alarms.AlarmRinger.isRinging
        ringingAlarms.clear()
        ids.forEach { dismissDone(context, it) }
        // The ring now plays from the app: it is stopped even if its notification was already tapped away.
        app.wakelark.alarms.AlarmRinger.stopAll()
        return ids.isNotEmpty() || sounding
    }

    /**
     * The rig's cleanup (test mode alarm-stop): Stop for every alarm, including a ring notification this process no longer
     * tracks (the app restarted while it rang). The count of ring notifications cancelled comes back.
     */
    fun stopEveryRing(context: Context): Int {
        val posted = try { notifications(context).activeNotifications.filter { it.notification.channelId == CHANNEL_ALARM } } catch (e: Exception) { emptyList() }
        silenceAlarms(context)
        posted.forEach { notifications(context).cancel(it.id); Hub.onDismissed?.invoke(it.id - 7000) }
        return posted.size
    }

    /** The alarm ids in [ringing] whose done notification is still among the [posted] notification ids. */
    internal fun stillRinging(ringing: Collection<Int>, posted: Set<Int>): List<Int> =
        ringing.filter { notificationId(it) in posted }

    fun dismissAllDone(context: Context) {
        ringingAlarms.clear()
        app.wakelark.alarms.AlarmRinger.stopAll()
        notifications(context).activeNotifications
            .filter { it.id >= 7000 && it.id < 17000 && (!it.isOngoing || it.notification.channelId == CHANNEL_ALARM) }
            .forEach { notifications(context).cancel(it.id) }
    }

    // ── notifications ──────────────────────────────────────────

    fun createChannels(context: Context) {
        val nm = notifications(context)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_RUNNING, "Timers running", NotificationManager.IMPORTANCE_LOW))
        val done = NotificationChannel(CHANNEL_DONE, "Timer done", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
            )
            enableVibration(true)
        }
        nm.createNotificationChannel(done)
        // The alarm's notification, heads-up and full screen but soundless; AlarmRinger plays the ring.
        // A soundless channel, not setSilent(): a silenced notification skips the heads-up and the full-screen intent.
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ALARM, "Alarm ringing", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)
            enableVibration(false)
        })
    }

    private fun showRunning(context: Context, t: Timer) {
        val n = NotificationCompat.Builder(context, CHANNEL_RUNNING)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if (t.alarm) "Alarm" else "Timer ${t.id}" + (t.label?.let { ": $it" } ?: ""))
            .setContentText(if (t.alarm) t.clockText else if (t.remind) "Reminder" else "${TimerCommand.spoken(t.durationMs)} timer")
            .setWhen(t.endsAt)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(context))
            .addAction(0, "Cancel", actionPending(context, ACTION_CANCEL, t.id))
            .build()
        notifications(context).notify(notificationId(t.id), n)
    }

    private fun showDone(context: Context, t: Timer, insistent: Boolean) {
        val title = if (t.alarm) "Alarm" else if (t.remind) "Reminder" else "Timer done"
        val nm = notifications(context)
        // When it is being spoken, it is posted silently (the voice is the alarm) and rings only if the repeats go unanswered.
        if (!insistent) {
            nm.notify(notificationId(t.id), NotificationCompat.Builder(context, CHANNEL_RUNNING)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(title)
                .setContentText(t.doneLine)
                .setAutoCancel(true)
                .setContentIntent(openApp(context))
                .addAction(0, "Dismiss", actionPending(context, ACTION_DISMISS, t.id))
                .setDeleteIntent(actionPending(context, ACTION_DISMISS, t.id))
                .build())
            return
        }
        val n = NotificationCompat.Builder(context, if (t.alarm) CHANNEL_ALARM else CHANNEL_DONE)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(t.doneLine)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setAutoCancel(!t.alarm)
            .setContentIntent(if (t.alarm) ringScreen(context, t) else openApp(context))
            .addAction(0, if (t.alarm) "Stop" else "Dismiss", actionPending(context, ACTION_DISMISS, t.id))
            // Swiping it away is a dismiss too. Programmatic cancel() does not send this.
            .setDeleteIntent(actionPending(context, ACTION_DISMISS, t.id))
            .also { b ->
                if (t.alarm) {
                    b.addAction(0, "Snooze", actionPending(context, ACTION_SNOOZE, t.id, t.label))
                    // Wakes the screen and shows the ringing screen over the lock screen (Android 14 lets the user switch this off).
                    b.setFullScreenIntent(ringScreen(context, t), true)
                    b.setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    // AlarmRinger plays the ring; the notification (CHANNEL_ALARM) makes no sound.
                    b.setOngoing(true)
                }
            }
            .build()
        // Rings until dismissed when nobody heard it spoken.
        if (!t.alarm) n.flags = n.flags or android.app.Notification.FLAG_INSISTENT
        // Android 11's SystemUI opens a full-screen intent only for a new notification, and an update of the
        // countdown (same id) never opened the ring screen on the Pixel 2 (rig, 2026-11-24): post the ring as new.
        if (t.alarm) nm.cancel(notificationId(t.id))
        nm.notify(notificationId(t.id), n)
    }

    private fun notificationId(id: Int) = 7000 + id
    private fun notifications(c: Context) = c.getSystemService(NotificationManager::class.java)
    private fun alarmManager(c: Context) = c.getSystemService(AlarmManager::class.java)

    private fun firePending(c: Context, id: Int): PendingIntent = actionPending(c, ACTION_FIRE, id)

    /** The broadcast a notification button or the ringing screen sends ([TimerReceiver]). */
    fun actionIntent(c: Context, action: String, id: Int, label: String? = null): Intent =
        Intent(c, TimerReceiver::class.java).setAction(action).putExtra(EXTRA_ID, id).also { i -> label?.let { i.putExtra(EXTRA_LABEL, it) } }

    private fun actionPending(c: Context, action: String, id: Int, label: String? = null): PendingIntent {
        val i = actionIntent(c, action, id, label)
        val code = id * 10 + when (action) { ACTION_FIRE -> 1; ACTION_CANCEL -> 2; ACTION_SNOOZE -> 4; else -> 3 }
        return PendingIntent.getBroadcast(c, code, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun ringIntent(c: Context, t: Timer): Intent = Intent(c, app.wakelark.alarms.AlarmRingActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        .putExtra(EXTRA_ID, t.id).putExtra(EXTRA_LABEL, t.label)
        .putExtra(app.wakelark.alarms.AlarmRingActivity.EXTRA_LINE, t.doneLine)

    private fun ringScreen(c: Context, t: Timer): PendingIntent =
        PendingIntent.getActivity(c, 7000 + t.id, ringIntent(c, t), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun openApp(c: Context): PendingIntent = PendingIntent.getActivity(
        c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

/** Timer, alarm and stopwatch broadcasts: a timer or the stopwatch day limit fired, or a notification button was tapped. */
class TimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // The Lap button: the same lap as saying "lap", but silent (the reply is not spoken for a tap).
        if (intent.action == StopwatchManager.ACTION_LAP) {
            StopwatchManager.run(context, StopwatchCommand.LAP)
            app.wakelark.state.ActionLog.done("ui", "stopwatch_lap", "")
            return
        }
        if (intent.action == StopwatchManager.ACTION_LIMIT || intent.action == StopwatchManager.ACTION_STOP) {
            StopwatchManager.onAction(context, intent.action)
            if (intent.action == StopwatchManager.ACTION_STOP) app.wakelark.state.ActionLog.done("ui", "stopwatch_stop", "")
            return
        }
        val id = intent.getIntExtra(TimerManager.EXTRA_ID, -1)
        if (id < 0) return
        // A tap on a notification or the ring screen: the assistant hears of it (row 915). The label names which one.
        val t = TimerManager.find(context, null).firstOrNull { it.id == id }
        val label = t?.label ?: intent.getStringExtra(TimerManager.EXTRA_LABEL) ?: ""
        when (intent.action) {
            TimerManager.ACTION_CANCEL -> if (t?.alarm == true) "cancel_alarm" else "cancel_timer"
            TimerManager.ACTION_SNOOZE -> "snooze_alarm"
            TimerManager.ACTION_DISMISS -> "stop_ringing"
            else -> null
        }?.let { app.wakelark.state.ActionLog.done("ui", it, label) }
        when (intent.action) {
            TimerManager.ACTION_FIRE -> TimerManager.fire(context, id)
            TimerManager.ACTION_CANCEL -> {
                TimerManager.find(context, null).firstOrNull { it.id == id }?.let { TimerManager.cancel(context, it) }
                TimerManager.Hub.onDismissed?.invoke(id)
            }
            TimerManager.ACTION_SNOOZE -> {
                TimerManager.snooze(context, id, intent.getStringExtra(TimerManager.EXTRA_LABEL))
                TimerManager.Hub.onDismissed?.invoke(id)
            }
            TimerManager.ACTION_DISMISS -> {
                AppLogger.i("TimerReceiver", "timer $id dismissed from the notification")
                TimerManager.dismissDone(context, id)
                // Stops the spoken repeats too, not only the notification.
                TimerManager.Hub.onDismissed?.invoke(id)
            }
        }
    }
}

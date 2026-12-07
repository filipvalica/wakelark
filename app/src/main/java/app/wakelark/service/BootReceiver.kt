package app.wakelark.service

import android.content.Intent
import app.wakelark.settings.SettingsManager
import app.wakelark.timers.TimerManager
import app.wakelark.util.AppLogger

/** Starts VoiceService after device boot, restores timers after an app update, and notes another app's alarm change. */
class BootReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: android.content.Context, intent: Intent) {
        val actionName = intent.action
        // The Clock app's alarms cannot be read, only the phone's next alarm: a change by another app goes to the assistant (row 915).
        if (actionName == android.app.AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED) {
            val next = context.getSystemService(android.app.AlarmManager::class.java)?.nextAlarmClock
            if (next?.showIntent?.creatorPackage == context.packageName) return  // Wakelark's own alarm, logged where it was set
            app.wakelark.state.ActionLog.otherAppAlarm(next?.let {
                java.time.Instant.ofEpochMilli(it.triggerTime).atZone(java.time.ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ofPattern("EEE HH:mm"))
            })
            return
        }
        // An app update clears the app's alarms and notifications: put the timers, alarms and stopwatch back.
        if (actionName == Intent.ACTION_MY_PACKAGE_REPLACED) {
            TimerManager.createChannels(context)
            TimerManager.rescheduleAll(context)
            app.wakelark.timers.StopwatchManager.restore(context)
            AppLogger.i("VoiceService", "App updated: timers and alarms rescheduled")
            return
        }
        if (actionName != Intent.ACTION_BOOT_COMPLETED) {
            AppLogger.d("VoiceService", "BootReceiver ignored action=$actionName")
            return
        }
        // Alarms do not survive a reboot; timers that ended while the phone was off ring now.
        TimerManager.rescheduleAll(context)
        app.wakelark.timers.StopwatchManager.restore(context)

        val settingsManager = SettingsManager.getInstance(context)
        if (!settingsManager.isVoiceModeEnabled()) {
            AppLogger.i("VoiceService", "Boot completed — voice mode is off, not starting VoiceService")
            return
        }

        AppLogger.i("VoiceService", "Boot completed — voice mode on, starting VoiceService")
        val serviceIntent = Intent(context, VoiceService::class.java).apply {
            action = VoiceService.ACTION_START
        }
        context.startForegroundService(serviceIntent)
    }
}

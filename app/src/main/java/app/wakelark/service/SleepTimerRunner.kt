package app.wakelark.service

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import app.wakelark.audio.CallState
import app.wakelark.camera.CameraMode
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger

/**
 * Runs the [SleepTimer] rules: restarts the count on a wake, a button press, a typed turn or arming,
 * looks again on the cue handler while voice mode is on, and turns voice mode off when the time is up.
 */
class SleepTimerRunner(private val context: Context, private val conv: Conversation, private val cueHandler: Handler, private val host: Host) {

    /** Settings are read on use: the service creates them in onCreate, after this helper may exist. */
    interface Host {
        val settings: SettingsManager
        val powerHolds: PowerHolds
        val voiceModeEnabled: Boolean
        fun applyVoiceMode(on: Boolean, why: String)
    }

    private val settingsManager get() = host.settings
    private val powerHolds get() = host.powerHolds
    private val voiceModeEnabled get() = host.voiceModeEnabled

    /** A wake, a button press, a typed turn or arming: the count starts again from now. */
    fun sleepTimerRestart(why: String) {
        settingsManager.setSleepFrom(SystemClock.elapsedRealtime())
        AppLogger.d(TAG, "Sleep timer restarted ($why)")  // the pending check sees the new start and waits again
    }

    /** Posts the next look while voice mode is on; cancels it when off. Measured on elapsed realtime, checked again when it runs. */
    fun sleepTimerSchedule() {
        cueHandler.removeCallbacks(sleepTimerCheck)
        if (!voiceModeEnabled) return
        // Never set (a start from boot with no arming): count from now.
        if (settingsManager.getSleepFrom() <= 0L) settingsManager.setSleepFrom(SystemClock.elapsedRealtime())
        cueHandler.post(sleepTimerCheck)
    }

    private fun sleepTimerBusy() = conv.isVoiceActive || conv.turnInFlight || CameraMode.isOpen || CallState.inCall(context) || sleepHeldByCharging()

    /** Charging with a device whose "Keep listening when charging" is on (a car): the timer waits; unplugging starts the count again. */
    private fun sleepHeldByCharging(): Boolean {
        if (!powerHolds.isCharging()) return false
        val d = app.wakelark.settings.DeviceStore.load(settingsManager).noSleepDevice(app.wakelark.audio.ConnectedDevices.read(context)) ?: return false
        settingsManager.setSleepFrom(SystemClock.elapsedRealtime())
        AppLogger.d(TAG, "Sleep timer held: charging with ${d.id}")
        return true
    }

    /** The service is going: cancel the pending check. */
    fun stop() {
        cueHandler.removeCallbacks(sleepTimerCheck)
    }

    private val sleepTimerCheck: Runnable = object : Runnable { override fun run() {
        if (!voiceModeEnabled) return
        val minutes = settingsManager.getSleepTimerMinutes()
        when (val n = SleepTimer.next(SystemClock.elapsedRealtime(), settingsManager.getSleepFrom(), minutes, busy = sleepTimerBusy())) {
            is SleepTimer.Next.Wait -> cueHandler.postDelayed(this, n.ms)
            SleepTimer.Next.TurnOff -> {
                // The same steps as the voice mode button, with no cue of any kind (the request: no interruptions in a public place).
                AppLogger.i(TAG, "Sleep timer: no wake for $minutes min — voice mode off, listening stopped")
                settingsManager.setVoiceModeEnabled(false)
                host.applyVoiceMode(false, "sleep timer")
                app.wakelark.ui.VoiceSessionState.voiceModeTurnedOff()
            }
        }
    } }

    companion object {
        private const val TAG = "VoiceService"
    }
}

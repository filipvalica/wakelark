package app.wakelark.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.PowerManager
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger

/**
 * The voice service's power holds: the partial wake lock that keeps the mic alive while armed
 * (a short lease renewed hourly on battery, dropped while charging) and the dim screen hold
 * taken while charging with a device whose "keep phone on" switch is on.
 */
class PowerHolds(
    private val service: Service,
    private val handler: Handler,
    private val settings: () -> SettingsManager,
    private val voiceModeOn: () -> Boolean,
) {
    private var wakeLock: PowerManager.WakeLock? = null
    private val wakeLockGuard = Any()
    /** Held while charging with a device whose "keep phone on" switch is on ([ScreenHoldPolicy]). Main thread only. */
    private var screenLock: PowerManager.WakeLock? = null

    fun acquireWakeLock() {
        synchronized(wakeLockGuard) {
            if (wakeLock?.isHeld == true) {
                return
            }
            val powerManager = service.getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "Wakelark::MicWakeLock"
            ).apply {
                acquire(WakeLockPolicy.LEASE_MS) // a short lease, renewed hourly while armed on battery (A8: the 10 h cap ended it mid-day)
            }
        }
        handler.removeCallbacks(wakeLockRenew)
        handler.postDelayed(wakeLockRenew, WakeLockPolicy.RENEW_MS)
        AppLogger.d(TAG, "WakeLock acquired")
    }

    /** Hourly: renew the lease while armed on battery; the charger rule (no lock while charging) is kept and logged. */
    private val wakeLockRenew: Runnable = object : Runnable {
        override fun run() {
            val charging = isCharging()
            val action = WakeLockPolicy.onTick(armed = voiceModeOn(), charging = charging, held = isWakeLockHeld())
            when (action) {
                WakeLockPolicy.Action.RENEW -> { releaseWakeLock(); acquireWakeLock() }
                WakeLockPolicy.Action.RELEASE -> releaseWakeLock()
                WakeLockPolicy.Action.NONE -> Unit
            }
            AppLogger.i(TAG, WakeLockPolicy.logLine(action, charging))
            if (action == WakeLockPolicy.Action.NONE) handler.postDelayed(this, WakeLockPolicy.RENEW_MS)
        }
    }

    fun releaseWakeLock() {
        handler.removeCallbacks(wakeLockRenew)
        val lockToRelease = synchronized(wakeLockGuard) {
            val heldLock = wakeLock
            wakeLock = null
            heldLock
        }
        try {
            lockToRelease?.let { if (it.isHeld) it.release() }
            AppLogger.d(TAG, "WakeLock released")
        } catch (e: Exception) {
            AppLogger.e(TAG, "WakeLock release error", e)
        }
    }

    fun isCharging(): Boolean = try {
        val st = service.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        (st?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    } catch (_: Exception) { false }

    /**
     * Takes or drops the screen hold ([ScreenHoldPolicy]). Called when the charger, the connected devices, voice
     * mode or the Devices page change. [charging] is passed by the charger broadcast, whose own word is newer
     * than the battery's sticky state. A dim screen lock from the service: the app is usually not in front in a
     * car dock, so a window flag would not cover it.
     */
    fun updateScreenHold(reason: String, charging: Boolean = isCharging()) {
        try {
            val device = app.wakelark.settings.DeviceStore.load(settings()).screenHoldDevice(app.wakelark.audio.ConnectedDevices.read(service))
            val want = ScreenHoldPolicy.shouldHold(voiceModeOn(), charging, device != null)
            when (ScreenHoldPolicy.action(want, screenLock?.isHeld == true)) {
                ScreenHoldPolicy.Action.ACQUIRE -> {
                    @Suppress("DEPRECATION")
                    screenLock = (service.getSystemService(Context.POWER_SERVICE) as PowerManager)
                        .newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK, "Wakelark::ScreenHold").apply { setReferenceCounted(false); acquire() }
                    AppLogger.i(TAG, "Screen hold on ($reason): charging with ${device?.id}")
                }
                ScreenHoldPolicy.Action.RELEASE -> {
                    releaseScreenHold()
                    AppLogger.i(TAG, "Screen hold off ($reason): ${ScreenHoldPolicy.why(voiceModeOn(), charging, device != null)}")
                }
                ScreenHoldPolicy.Action.NONE -> Unit
            }
        } catch (e: Exception) { AppLogger.w(TAG, "screen hold skipped: ${e.javaClass.simpleName}") }
    }

    fun releaseScreenHold() {
        try { screenLock?.takeIf { it.isHeld }?.release() } catch (e: Exception) { AppLogger.w(TAG, "screen hold release: ${e.javaClass.simpleName}") }
        screenLock = null
    }

    fun isWakeLockHeld(): Boolean = synchronized(wakeLockGuard) {
        wakeLock?.isHeld == true
    }


    private companion object { const val TAG = "VoiceService" }
}

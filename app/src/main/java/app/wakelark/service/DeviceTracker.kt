package app.wakelark.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import app.wakelark.R
import app.wakelark.audio.ConnectedDevices
import app.wakelark.audio.MicGuardState
import app.wakelark.settings.DeviceStore
import app.wakelark.settings.DevicesActivity
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger
import app.wakelark.wakeword.DeviceBook

/**
 * The device log: every audio device that connects is written to the [DeviceBook] with its first and last
 * seen time. The first time a device with a mic connects without a calibration, one quiet notification offers
 * to calibrate it (the Devices page also marks the row "Not calibrated"). The offer is never spoken: a
 * conversation may be running, and a driver should not be asked questions out of the blue.
 */
internal class DeviceTracker(private val context: Context, private val settings: SettingsManager) {
    companion object {
        private const val TAG = "DeviceLog"
        private const val CHANNEL = "wakelark_devices"
        private const val NOTIFY_ID = 7920
    }

    /** Call when the audio outputs or inputs changed, and once at start. Safe to call often. */
    fun onDevicesChanged(now: Long = System.currentTimeMillis()) {
        try {
            val connected = ConnectedDevices.read(context)
            // A device the mic guard found silent is tried again once it has gone and come back.
            MicGuardState.onConnected(connected.map { it.id }).forEach { AppLogger.i(TAG, "$it left: its mic is tried again the next time it connects") }
            val book = DeviceStore.load(settings, now)
            val before = book.all().associateBy { it.id }
            val fresh = book.seen(connected, now)
            for (c in connected) {
                if (c.id in fresh) AppLogger.i(TAG, "New device: ${c.name} (${c.kind}), own mic=${c.hasMic}")
                else if (before[c.id]?.let { now - it.lastSeenMs > 60_000L } == true) AppLogger.i(TAG, "Device connected: ${c.name} (${c.kind}), own mic=${c.hasMic}")
            }
            DeviceStore.save(settings)
            val offer = connected.firstOrNull { it.hasMic && book.get(it.id)?.let { d -> !d.calibrated && !d.offered } == true }
            if (offer != null && notifyOffer(offer)) {
                book.update(offer.id) { it.copy(offered = true) }
                DeviceStore.save(settings)
            }
        } catch (e: Exception) { AppLogger.w(TAG, "device log skipped: ${e.javaClass.simpleName}") }
    }

    private fun notifyOffer(d: DeviceBook.Connected): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !nm.areNotificationsEnabled()) return false
        nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.devices_channel), NotificationManager.IMPORTANCE_LOW))
        val tap = PendingIntent.getActivity(context, NOTIFY_ID, Intent(context, DevicesActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(context.getString(R.string.devices_offer_title, d.name))
            .setContentText(context.getString(R.string.devices_offer_text))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(tap).setAutoCancel(true).setTimeoutAfter(60 * 60_000L).build()
        return try { nm.notify(NOTIFY_ID, n); AppLogger.i(TAG, "Offered to calibrate ${d.name}"); true } catch (e: SecurityException) { false }
    }
}

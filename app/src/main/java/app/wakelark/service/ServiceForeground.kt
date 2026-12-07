package app.wakelark.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import androidx.core.app.NotificationCompat
import app.wakelark.R
import app.wakelark.api.ConnectionMonitor
import app.wakelark.camera.VoicePhoto
import app.wakelark.ui.MainActivity
import app.wakelark.util.AppLogger

/**
 * The voice service's foreground notification and service types: starts the service in the
 * foreground (microphone, plus camera and location when granted), retries when Android refuses,
 * and keeps the notification's status, connection and audio route current.
 */
class ServiceForeground(
    private val service: Service,
    private val handler: Handler,
    private val voiceModeOn: () -> Boolean,
    private val connection: () -> ConnectionMonitor.ConnectionState,
) {
    var lastStatus = "Starting up..."
        private set
    /** The audio route shown after the status, e.g. " · Example Buds". */
    var audioRoute = ""
    var hasEnteredForeground = false
    /** The foreground service holds the camera type, so a voice photo can be taken with the app closed. */
    var hasCamera = false
        private set
    /** The service holds the location type, so a parking fix works with the app in the background. */
    var hasLocation = false
        private set

    /**
     * The camera type is added when the camera is granted, and the location type when location
     * is ("remember where I parked": without it a fix asked for with the app in the
     * background counts as background location and never comes). Android allows either only
     * while the app is on screen, so a start from the background (boot) falls back to
     * microphone only, and [addGrantedTypes] adds them the next time the app is opened.
     */
    fun start(retriesDone: Int = 0) {
        val notification = build(lastStatus, ConnectionMonitor.ConnectionState.Unknown)
        val extra = extraTypes()
        try {
            if (extra != 0) {
                service.startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or extra)
                noteTypes(extra)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                service.startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                service.startForeground(NOTIFICATION_ID, notification)
            }
            hasEnteredForeground = true
        } catch (e: SecurityException) {
            if (extra != 0) {
                AppLogger.w(TAG, "startForeground(microphone|$extra) refused, trying fewer types: ${e.message?.take(160)}")
                // Location is the newest type: drop it first, so a refusal there keeps the camera as before.
                val camera = extra and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                for (t in listOf(camera, 0).distinct().filter { it != extra }) {
                    try {
                        service.startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or t)
                        noteTypes(t)
                        hasEnteredForeground = true
                        return
                    } catch (_: SecurityException) { }
                }
            }
            /*
             * Android refuses a microphone foreground service started while the app is not
             * in an eligible (visible) state. Uncaught, this crashes the app (for example on
             * REARM_WAKE_WORD). Log it and retry shortly.
             */
            val micGranted = androidx.core.content.ContextCompat.checkSelfPermission(service, android.Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            val delay = FgsRetry.nextDelayMs(retriesDone, micGranted)
            if (delay == null) {
                AppLogger.e(TAG, "startForeground(microphone) refused — not retrying on a timer (microphone permission ${if (micGranted) "granted, retries used up" else "missing: the next start after it is granted tries again"}): ${e.message?.take(160)}")
                return
            }
            AppLogger.e(TAG, "startForeground(microphone) refused — retrying in ${delay}ms: ${e.message?.take(160)}")
            handler.postDelayed({ if (!hasEnteredForeground) start(retriesDone + 1) }, delay)
        }
    }

    /**
     * Camera and location service types for what is granted now, from the version each is
     * enforced on: location while in use from Android 10, the camera from 11.
     */
    private fun extraTypes(): Int {
        var t = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && VoicePhoto.hasPermission(service)) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && app.wakelark.parking.ParkingManager.hasPermission(service)) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        return t
    }

    private fun noteTypes(types: Int) {
        if (types and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA != 0) hasCamera = true
        if (types and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION != 0) hasLocation = true
    }

    fun ensureStarted() {
        if (hasEnteredForeground) { addGrantedTypes(); return }
        start()
    }

    /**
     * Called on every start intent; most come from the app on screen, when the camera and
     * location types are allowed.
     */
    fun addGrantedTypes() {
        val extra = extraTypes()
        if (extra == 0) return
        val camOk = hasCamera || extra and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA == 0
        val locOk = hasLocation || extra and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION == 0
        if (camOk && locOk) return
        try {
            service.startForeground(NOTIFICATION_ID, build(lastStatus, connection()),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or extra)
            noteTypes(extra)
            AppLogger.i(TAG, "Camera/location added to the foreground service ($extra)")
        } catch (e: Exception) {
            AppLogger.d(TAG, "Camera/location type not allowed yet: ${e.message?.take(120)}")
        }
    }

    fun post(status: String = lastStatus, state: ConnectionMonitor.ConnectionState = connection()) {
        val notificationManager = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(NOTIFICATION_ID, build(status, state))
    }

    fun update(status: String) {
        lastStatus = status
        post(status)
    }

    fun updateForConnection(connectionState: ConnectionMonitor.ConnectionState) = post(state = connectionState)

    fun rebuildWithCurrentState() =
        post(if (voiceModeOn()) lastStatus else service.getString(R.string.notification_voice_mode_off))

    private fun build(status: String, connectionState: ConnectionMonitor.ConnectionState): Notification {
        val pendingIntent = PendingIntent.getActivity(
            service, 0,
            Intent(service, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(service, VoiceService::class.java).apply { action = VoiceService.ACTION_STOP }
        val stopPendingIntent = PendingIntent.getService(
            service, 1, stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val connStatus = when (connectionState) {
            is ConnectionMonitor.ConnectionState.Connected -> " — Connected"
            is ConnectionMonitor.ConnectionState.Connecting -> " — Connecting…"
            is ConnectionMonitor.ConnectionState.Error -> " — Disconnected"
            else -> ""
        }

        val title = if (voiceModeOn()) {
            service.getString(R.string.app_name) + connStatus
        } else {
            service.getString(R.string.app_name) + " — Voice mode off"
        }
        val content = if (voiceModeOn()) status + audioRoute else service.getString(R.string.notification_voice_mode_off)

        return NotificationCompat.Builder(service, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pendingIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopPendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, service.getString(R.string.app_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps ${service.getString(R.string.app_name)} running in the background"
            setShowBadge(false)
        }
        val notificationManager = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.createNotificationChannel(channel)
    }

    private companion object {
        const val TAG = "VoiceService"
        const val NOTIFICATION_ID = 1001
        const val CHANNEL_ID = "wakelark_voice_channel"
    }
}

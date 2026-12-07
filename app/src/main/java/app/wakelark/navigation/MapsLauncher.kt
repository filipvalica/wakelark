package app.wakelark.navigation

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import app.wakelark.R
import app.wakelark.util.AppLogger

/**
 * Opens Google Maps for a [NavigationCommand] or the parking spot. Android 10 and later stop a
 * background service from opening a screen unless the app is on screen (or may draw over
 * other apps), and the refusal is silent, so there is no way to tell afterwards whether it
 * worked. Camera mode only says "needs the app on screen"; navigation is wanted most with the
 * phone in a pocket or a mount, so when the app is not on screen it also posts a notification
 * whose tap starts the same navigation (a notification tap is always allowed to open a screen).
 * Full-screen intents are not used: Android 14 keeps them for calls and alarms. From Android 15
 * the overlay exemption no longer counts ([MapsPolicy]), and the notification is posted whenever
 * the app is not on screen, together with the start attempt.
 */
object MapsLauncher {
    private const val TAG = "MapsLauncher"
    const val MAPS_PACKAGE = "com.google.android.apps.maps"
    private const val CHANNEL = "directions"
    private const val NOTIFICATION_ID = 7900
    /** A stale "Start navigation" left in the shade is worse than none. */
    private const val NOTIFICATION_TIMEOUT_MS = 10 * 60_000L

    /** OPENED_AND_NOTIFIED: started, and a tap-to-start notification is up in case Android refused the start silently. */
    enum class Outcome { OPENED, OPENED_AND_NOTIFIED, NOTIFIED, NOTHING }

    /** The best intent this phone can handle: Maps navigation, else any maps app, else the browser. */
    fun intentFor(context: Context, destination: String, mode: NavigationCommand.Mode): Intent? {
        val pm = context.packageManager
        val candidates = listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse(NavigationCommand.navigationUri(destination, mode))).setPackage(MAPS_PACKAGE),
            Intent(Intent.ACTION_VIEW, Uri.parse(NavigationCommand.geoUri(destination))),
            Intent(Intent.ACTION_VIEW, Uri.parse(NavigationCommand.webUri(destination, mode))),
        )
        return candidates.firstOrNull { it.resolveActivity(pm) != null }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** A Maps search around the phone ([NearbyCommand]): Maps, else any maps app, else the browser. */
    fun searchIntentFor(context: Context, what: String): Intent? {
        val pm = context.packageManager
        val candidates = listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse(NearbyCommand.geoUri(what))).setPackage(MAPS_PACKAGE),
            Intent(Intent.ACTION_VIEW, Uri.parse(NearbyCommand.geoUri(what))),
            Intent(Intent.ACTION_VIEW, Uri.parse(NearbyCommand.webUri(what))),
        )
        return candidates.firstOrNull { it.resolveActivity(pm) != null }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Opens navigation to [destination] ([label] is what the user is shown). Whenever the app is
     * not truly on screen the notification is posted too, because an allowed start can still be
     * refused without a sound.
     */
    fun start(context: Context, destination: String, mode: NavigationCommand.Mode, label: String): Outcome {
        val intent = intentFor(context, destination, mode) ?: return Outcome.NOTHING
        return open(context, intent, mode.name.lowercase(), label)
    }

    /** The start-or-notify logic shared by navigation and searches ([searchIntentFor]). */
    fun open(context: Context, intent: Intent, kind: String, label: String): Outcome {
        var opened = false
        if (ActivityStarter.canOpenNow(context)) {
            try {
                ActivityStarter.start(context, intent)
                AppLogger.i(TAG, "opened ${intent.data?.scheme} ($kind)")
                opened = true
            } catch (e: Exception) {
                AppLogger.w(TAG, "could not open maps: ${e.message}")
            }
        }
        val notified = if (!opened || MapsPolicy.alsoNotify(Build.VERSION.SDK_INT, ActivityStarter.foreground())) notify(context, intent, label) else false
        return when {
            opened && notified -> Outcome.OPENED_AND_NOTIFIED
            opened -> Outcome.OPENED
            notified -> Outcome.NOTIFIED
            else -> Outcome.NOTHING
        }
    }

    private fun notify(context: Context, intent: Intent, label: String): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        if (!nm.areNotificationsEnabled()) return false
        // The place can be a home address: private on the lock screen, the generic text in its place.
        nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.channel_directions), NotificationManager.IMPORTANCE_HIGH)
            .apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE })
        if (nm.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val tap = PendingIntent.getActivity(context, NOTIFICATION_ID, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentTitle(context.getString(R.string.directions_notification_title, label))
            .setContentText(context.getString(R.string.directions_notification_text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_map)
                .setContentTitle(context.getString(R.string.directions_notification_public))
                .build())
            .setContentIntent(tap)
            .addAction(0, context.getString(R.string.directions_notification_action), tap)
            .setAutoCancel(true)
            .setTimeoutAfter(NOTIFICATION_TIMEOUT_MS)
            .build()
        return try {
            nm.notify(NOTIFICATION_ID, n)
            AppLogger.i(TAG, "posted the start-navigation notification")
            true
        } catch (e: SecurityException) {
            AppLogger.w(TAG, "notification refused: ${e.message}")
            false
        }
    }
}

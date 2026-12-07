package app.wakelark.play

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import app.wakelark.R
import app.wakelark.navigation.ActivityStarter
import app.wakelark.navigation.MapsPolicy
import app.wakelark.util.AppLogger

/**
 * Opening another app's screen (a player, or any app by name). Android 10 and later stop a
 * background service from doing that, so the rule is the one Maps uses and is not repeated:
 * [ActivityStarter.canOpenNow] decides whether to try, and [MapsPolicy.alsoNotify] whether the
 * "tap to start" notification goes up as well (Android refuses silently). Only the
 * notification's words differ, which is why this posts its own.
 */
object AppLauncher {
    private const val TAG = "AppLauncher"
    private const val CHANNEL = "apps"
    private const val NOTIFICATION_ID = 6998  // outside 7000..17000, which TimerManager.dismissAllDone clears
    private const val NOTIFICATION_TIMEOUT_MS = 10 * 60_000L

    /** Launcher apps by label, without this app. */
    fun launcherApps(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        return pm.queryIntentActivities(main, 0)
            .mapNotNull { ri ->
                val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == context.packageName) null else AppEntry(ri.loadLabel(pm).toString(), pkg)
            }
            .distinctBy { it.pkg }
    }

    fun launchIntent(context: Context, pkg: String): Intent? =
        context.packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * Starts [intent] when Android allows it, and posts the tap notification when it does not
     * or when the start could be refused silently. [title] is what the notification says.
     */
    fun openOrNotify(context: Context, intent: Intent, kind: String, title: String): Delivered {
        var opened = false
        if (ActivityStarter.canOpenNow(context)) {
            try {
                app.wakelark.navigation.ActivityStarter.start(context, intent)
                AppLogger.i(TAG, "opened $kind")
                opened = true
            } catch (e: Exception) {
                AppLogger.w(TAG, "could not open $kind: ${e.message}")
            }
        }
        val notified = if (!opened || MapsPolicy.alsoNotify(Build.VERSION.SDK_INT, ActivityStarter.foreground())) notify(context, intent, title) else false
        return when {
            opened && notified -> Delivered.OPENED_AND_NOTIFIED
            opened -> Delivered.OPENED
            notified -> Delivered.NOTIFIED
            else -> Delivered.NOTHING
        }
    }

    private fun notify(context: Context, intent: Intent, title: String): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        if (!nm.areNotificationsEnabled()) return false
        // What was asked for can be private (a podcast, a book): the lock screen shows the generic text.
        nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.channel_apps), NotificationManager.IMPORTANCE_HIGH)
            .apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE })
        if (nm.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val tap = PendingIntent.getActivity(context, NOTIFICATION_ID, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(context.getString(R.string.apps_notification_text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(context.getString(R.string.apps_notification_public))
                .build())
            .setContentIntent(tap)
            .addAction(0, context.getString(R.string.apps_notification_action), tap)
            .setAutoCancel(true)
            .setTimeoutAfter(NOTIFICATION_TIMEOUT_MS)
            .build()
        return try {
            nm.notify(NOTIFICATION_ID, n)
            AppLogger.i(TAG, "posted the tap-to-start notification")
            true
        } catch (e: SecurityException) {
            AppLogger.w(TAG, "notification refused: ${e.message}")
            false
        }
    }
}

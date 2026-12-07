package app.wakelark.setup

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

/** Asks for a missing permission at the moment a voice command needs it, and returns the line to speak. */
class PermissionAsk(private val context: Context) {

    /**
     * A command needs a permission that is not granted: ask for it now, with the reason (the
     * guided setup no longer asks for the camera, calls or location). Returns the spoken line.
     * The question opens on the screen when Android lets this app do that, else it is a
     * notification to tap; after two refusals Android will not ask, so the line says where to
     * allow it instead.
     */
    fun askPermissionNow(feature: app.wakelark.setup.JustInTime.Feature): String {
        val action = app.wakelark.setup.JustInTime.decide(false, app.wakelark.setup.PermissionPromptActivity.refusals(context, feature))
        if (action == app.wakelark.setup.JustInTime.Action.SETTINGS) {
            AppLogger.i(TAG, "Permission ${feature.name.lowercase()}: refused twice, pointing to settings")
            return context.getString(R.string.jit_say_settings)
        }
        val intent = app.wakelark.setup.PermissionPromptActivity.intent(context, feature)
        val delivery = app.wakelark.setup.JustInTime.delivery(ActivityStarter.canOpenNow(context))
        AppLogger.i(TAG, "Permission ${feature.name.lowercase()}: asking ($delivery)")
        if (delivery == app.wakelark.setup.JustInTime.Delivery.SCREEN) {
            try {
                context.startActivity(intent)
                // Opening "succeeds" from the background on Android 10 to 14 and some phones still
                // block it: the notification goes along (the same rule as the maps screen).
                if (MapsPolicy.alsoNotify(Build.VERSION.SDK_INT, ActivityStarter.foreground())) postPermissionNotification(feature, intent)
                return context.getString(R.string.jit_say_screen)
            } catch (e: Exception) { AppLogger.w(TAG, "permission screen refused: ${e.message}") }
        }
        return if (postPermissionNotification(feature, intent)) context.getString(R.string.jit_say_notification) else context.getString(R.string.jit_say_settings)
    }

    private fun postPermissionNotification(feature: app.wakelark.setup.JustInTime.Feature, intent: Intent): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !nm.areNotificationsEnabled()) return false
        nm.createNotificationChannel(NotificationChannel("wakelark_permission", context.getString(R.string.jit_channel), NotificationManager.IMPORTANCE_HIGH))
        val tap = PendingIntent.getActivity(context, 7910 + feature.ordinal, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, "wakelark_permission")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(context.getString(R.string.jit_notification_title, context.getString(R.string.app_name)))
            .setContentText(context.getString(R.string.jit_notification_text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(tap).setAutoCancel(true).setTimeoutAfter(10 * 60_000L).build()
        return try { nm.notify(7910 + feature.ordinal, n); true } catch (e: SecurityException) { false }
    }

    private companion object { const val TAG = "VoiceService" }
}

package app.wakelark.testmark

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import app.wakelark.R
import app.wakelark.util.AppLogger

/**
 * An ongoing, silent notification while a phone test card runs: the current step and Pass, Fail, Skip
 * buttons, so a mark is a tap and not a spoken word. It appears when the bridge's reply
 * is a card step ([CardTracker]) and goes away when the card finishes or stops. No setting: with no
 * card running nothing is ever posted. A spoken "pass" keeps working and moves the notification too.
 */
object TestMarkNotifier {
    private const val TAG = "TestMark"
    private const val CHANNEL = "test_card"
    const val NOTIFICATION_ID = 7410
    const val ACTION_MARK = "app.wakelark.testmark.MARK"
    const val EXTRA_RESULT = "result"
    /** The card's title, carried on the buttons: the tracker is in memory only and the notification outlives the process. */
    const val EXTRA_CARD = "card"
    private const val TEXT_MAX = 400

    private val tracker = CardTracker()

    /** Called with every finished reply text. Cheap: one regex pass, nothing for an ordinary reply. */
    fun onReply(context: Context, reply: String, card: String? = null) {
        val ui = try { tracker.onReply(reply, card) } catch (e: Exception) { null } ?: return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        when (ui) {
            is MarkUi.Show -> post(context, nm, ui.title, "Step ${ui.n} of ${ui.of}", ui.text, actions = true)
            is MarkUi.Done -> post(context, nm, ui.title, "Card finished", ui.summary, actions = false)
            MarkUi.Clear -> nm.cancel(NOTIFICATION_ID)
        }
        AppLogger.i(TAG, "mark notification: ${ui.javaClass.simpleName}")
    }

    /** A line under the step when a tap could not reach the server. */
    fun onTapFailed(context: Context, why: String, card: String? = null) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val t = tracker.active ?: card ?: return
        post(context, nm, t, "Mark not sent", "$why Say pass, fail or skip instead.", actions = true)
    }

    private fun post(context: Context, nm: NotificationManager, card: String, step: String, text: String, actions: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !nm.areNotificationsEnabled()) {
            AppLogger.w(TAG, "notifications are off: no mark buttons")
            return
        }
        nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.channel_test_card), NotificationManager.IMPORTANCE_LOW))
        val b = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_agenda)
            .setContentTitle("$card: $step")
            .setContentText(text.take(TEXT_MAX))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text.take(TEXT_MAX)))
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOnlyAlertOnce(true)
            .setOngoing(actions)
            .setAutoCancel(!actions)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        if (actions) for (r in TestMarkRequest.Result.entries) b.addAction(0, label(context, r), tap(context, r, card))
        try { nm.notify(NOTIFICATION_ID, b.build()) } catch (e: SecurityException) { AppLogger.w(TAG, "notification refused: ${e.message}") }
    }

    private fun label(context: Context, r: TestMarkRequest.Result) = context.getString(
        when (r) { TestMarkRequest.Result.PASS -> R.string.test_mark_pass; TestMarkRequest.Result.FAIL -> R.string.test_mark_fail; TestMarkRequest.Result.SKIP -> R.string.test_mark_skip })

    private fun tap(context: Context, r: TestMarkRequest.Result, card: String): PendingIntent {
        val i = Intent(context, TestMarkReceiver::class.java).setAction(ACTION_MARK).putExtra(EXTRA_RESULT, r.word).putExtra(EXTRA_CARD, card)
        return PendingIntent.getBroadcast(context, r.ordinal, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}

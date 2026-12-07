package app.wakelark.alerts

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import app.wakelark.R
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * The Android half of [Alerts]: the long poll to the server (run by the voice service while it is
 * alive, so alerts keep coming when voice mode or the Sleep timer has turned listening off), the
 * week kept on disk for the Alerts screen, the notifications, and answering a question.
 * Notifications behave like a text message (sound, vibration, heads-up, and through Do Not Disturb
 * once the user has granted notification policy access); the service decides whether to read one aloud.
 */
object AlertCenter {
    private const val TAG = "Alerts"
    // v2: Android never raises the importance of an existing channel, so the silent "alerts" one is deleted.
    private const val CHANNEL = "alerts_v2"
    private const val OLD_CHANNEL = "alerts"
    private const val NOTIFY_BASE = 7300
    private const val NOTIFY_UNREACHABLE = 7299
    private const val WAIT_S = 50
    const val EXTRA_QID = "qid"
    private const val EXTRA_REPLY = "reply"
    private const val EXTRA_TEXT = "alert_text"
    const val EXTRA_INDEX = "index"
    const val EXTRA_NOTIFY = "notify"

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout((WAIT_S + 20).toLong(), TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()

    @Volatile var lastOkMs = 0L; private set
    @Volatile private var unreachableShown = false
    @Volatile private var thread: Thread? = null
    /** stop() bumps it: an interrupt that surfaces as an IOException inside OkHttp is not seen as one, so each loop also checks its own number. */
    @Volatile private var generation = 0
    /** Set while the Alerts screen is open, so it redraws when something arrives. */
    @Volatile var onChanged: (() -> Unit)? = null

    // ---------------------------------------------------------------- the kept week

    private fun file(c: Context) = File(c.filesDir, "alerts.json")

    fun kept(c: Context): List<Alert> = synchronized(lock) { Alert.listFromJson(try { file(c).readText() } catch (e: Exception) { null }) }

    /** Reads, changes and rewrites the kept list in one locked step, so two writers cannot lose each other's update. False when it could not be saved. */
    private fun update(c: Context, change: (List<Alert>) -> List<Alert>): Boolean = synchronized(lock) {
        val text = try { file(c).readText() } catch (e: Exception) { null }
        val before = Alert.listFromJson(text)
        if (before.isEmpty() && (text?.trim()?.length ?: 0) > 2) AppLogger.w(TAG, "alerts.json did not parse; the kept week starts again")
        try {
            val tmp = File(c.filesDir, "alerts.json.tmp")
            tmp.writeText(Alert.listToJson(change(before)))
            if (!tmp.renameTo(file(c))) throw java.io.IOException("rename failed")
            true
        } catch (e: Exception) {
            AppLogger.w(TAG, "alerts not saved: ${e.javaClass.simpleName}")
            false
        }
    }

    fun clock(c: Context, ts: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ts * 1000))

    // ---------------------------------------------------------------- the long poll

    /** Starts the poll if it is not running. [onNew] runs on the main thread with the alerts just shown. */
    fun start(c: Context, onNew: (List<Alert>) -> Unit) {
        if (thread?.isAlive == true) return
        val app = c.applicationContext
        val mine = generation
        thread = Thread({ loop(app, onNew, mine) }, "alerts-poll").apply { isDaemon = true; start() }
    }

    fun stop() {
        generation++
        thread?.interrupt()
        thread = null
    }

    private fun loop(c: Context, onNew: (List<Alert>) -> Unit, mine: Int) {
        var backoffMs = 15_000L
        lastOkMs = System.currentTimeMillis()
        while (!Thread.currentThread().isInterrupted && generation == mine) {
            val s = SettingsManager.getInstance(c)
            val waitMs = try {
                if (s.getServerUrl().isBlank()) 60_000L else pollOnce(c, s, onNew).also { backoffMs = 15_000L }
            } catch (e: InterruptedException) {
                return
            } catch (e: Exception) {
                if (generation != mine) return
                AppLogger.w(TAG, "alerts check failed: ${e.javaClass.simpleName}")
                backoffMs.also { backoffMs = (backoffMs * 2).coerceAtMost(120_000L) }
            }
            checkReachable(c)
            try { Thread.sleep(waitMs) } catch (e: InterruptedException) { return }
        }
    }

    /** One long poll. Returns how long to wait before the next. */
    private fun pollOnce(c: Context, s: SettingsManager, onNew: (List<Alert>) -> Unit): Long {
        val req = builder(s, "/v1/alerts?wait=$WAIT_S").get().build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            val o = JSONObject(r.body?.string() ?: "{}")
            lastOkMs = System.currentTimeMillis()
            if (!o.optBoolean("enabled", false)) return 10 * 60_000L   // the server has no alerts set up
            val arr = o.optJSONArray("alerts") ?: JSONArray()
            val got = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(Alert::fromJson) }
            if (got.isEmpty()) return 1_000L
            val nowS = System.currentTimeMillis() / 1000
            var fresh = emptyList<Alert>()
            val saved = update(c) { before ->
                val seen = before.map { it.id }.toSet()
                fresh = got.filter { it.id !in seen }   // served again after a lost confirm: shown once only
                Alerts.merge(before, fresh, nowS)
            }
            if (!saved) return 15_000L   // not acked: the server serves them again
            if (fresh.isNotEmpty()) {
                AppLogger.i(TAG, "${fresh.size} alert(s) arrived (${fresh.joinToString { it.source.ifBlank { "?" } }})")
                notify(c, fresh)
                main.post { onNew(fresh); onChanged?.invoke() }
            }
            ack(s, got.map { it.id })
            return 1_000L
        }
    }

    private fun ack(s: SettingsManager, ids: List<String>) {
        val body = JSONObject().put("ids", JSONArray(ids)).toString()
        client.newCall(builder(s, "/v1/alerts/ack").post(body.toRequestBody(JSON)).build()).execute().close()
    }

    private val JSON = "application/json".toMediaType()

    /** A request to the server with the token and app version (also the chat's audio download, ui/ChatAudio.kt). */
    fun builder(s: SettingsManager, path: String): Request.Builder {
        val token = s.getApiToken()
        return Request.Builder().url("${s.getServerUrl().trimEnd('/')}$path")
            .addHeader("x-app-version", app.wakelark.util.BuildInfo.LABEL)
            .also { if (token.isNotBlank()) it.addHeader("Authorization", "Bearer $token") }
            // In test mode the bridge serves this phone only the rig run's own alerts and questions (v0.75).
            .also { b -> app.wakelark.testmode.TestMode.runId()?.let { b.addHeader(app.wakelark.testmode.TestModeHeader.HEADER, it) } }
    }

    private fun phoneOnline(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun checkReachable(c: Context) {
        val down = Alerts.unreachable(lastOkMs, System.currentTimeMillis(), phoneOnline(c))
        if (down == unreachableShown) return
        unreachableShown = down
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        if (!down) {
            nm.cancel(NOTIFY_UNREACHABLE)
            AppLogger.i(TAG, "Server reachable again")
        } else {
            val since = clock(c, lastOkMs / 1000)
            AppLogger.w(TAG, "Server unreachable since $since")
            post(c, NOTIFY_UNREACHABLE, notificationBuilder(c).setContentTitle(c.getString(R.string.alerts_unreachable, since))
                .setContentText(c.getString(R.string.alerts_unreachable_text)).build())
        }
        main.post { onChanged?.invoke() }
    }

    fun unreachableSince(c: Context): String? =
        if (unreachableShown) clock(c, lastOkMs / 1000) else null

    // ---------------------------------------------------------------- notifications

    /**
     * Do Not Disturb: a text vibrates the phone and the watch with DND on, so the channel asks to bypass it. Android
     * only honours that once the app holds notification policy access (one switch in a system page, asked in setup),
     * and the flag cannot be changed on an existing channel, so the channel is recreated when the access changed.
     */
    private fun channel(c: Context, nm: NotificationManager) {
        nm.deleteNotificationChannel(OLD_CHANNEL)
        val bypass = nm.isNotificationPolicyAccessGranted
        val have = nm.getNotificationChannel(CHANNEL)
        if (have != null && have.canBypassDnd() == bypass) return
        if (have != null) nm.deleteNotificationChannel(CHANNEL)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, c.getString(R.string.alerts_channel), NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 250, 150, 250)
            setBypassDnd(bypass)
        })
    }

    /** [loud] false is for the one-line confirmation after a button tap: shown, but no sound or buzz. */
    private fun notificationBuilder(c: Context, loud: Boolean = true): NotificationCompat.Builder {
        c.getSystemService(NotificationManager::class.java)?.let { channel(c, it) }
        val open = PendingIntent.getActivity(c, NOTIFY_BASE, Intent(c, AlertsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_bell).setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(if (loud) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW).setSilent(!loud)
            .setContentIntent(open).setAutoCancel(true)
    }

    private fun post(c: Context, id: Int, n: android.app.Notification) {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        if (!nm.areNotificationsEnabled()) { AppLogger.w(TAG, "notification not shown: notifications are off for the app"); return }
        if (nm.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) AppLogger.w(TAG, "notification not shown: the alerts channel is switched off")
        try { nm.notify(id, n) } catch (e: SecurityException) { AppLogger.w(TAG, "notification refused: ${e.message}") }
    }

    private fun notifyId(a: Alert) = NOTIFY_BASE + 1 + (a.id.hashCode() and 0x3ff)

    private fun notify(c: Context, got: List<Alert>) {
        if (got.size > 3) {
            val style = NotificationCompat.InboxStyle()
            got.take(6).forEach { style.addLine(it.text.lineSequence().first()) }
            post(c, NOTIFY_BASE, notificationBuilder(c).setContentTitle(c.getString(R.string.alerts_many, got.size))
                .setContentText(got.first().text.lineSequence().first()).setStyle(style).build())
            return   // questions in a backlog are answered from the Alerts screen, not a stack of notifications
        }
        got.forEach { post(c, notifyId(it), if (it.open) question(c, it) else plain(c, it)) }
    }

    /** A plain alert carries a Reply box, like a text: the reply goes to the assistant as a typed message (ReplyReceiver). */
    private fun plain(c: Context, a: Alert): android.app.Notification {
        val input = androidx.core.app.RemoteInput.Builder(EXTRA_REPLY).setLabel(c.getString(R.string.alerts_reply)).build()
        val tap = Intent(c, ReplyReceiver::class.java).putExtra(EXTRA_TEXT, a.text).putExtra(EXTRA_NOTIFY, notifyId(a))
        // Mutable: Android writes the typed reply into this intent.
        val pi = PendingIntent.getBroadcast(c, notifyId(a) * 4 + 3, tap, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        val reply = NotificationCompat.Action.Builder(0, c.getString(R.string.alerts_reply), pi).addRemoteInput(input).setAllowGeneratedReplies(false).build()
        return notificationBuilder(c).setContentTitle(c.getString(R.string.alerts_title))
            .setContentText(a.text.lineSequence().first()).setStyle(NotificationCompat.BigTextStyle().bigText(a.text)).addAction(reply).build()
    }

    private fun question(c: Context, a: Alert): android.app.Notification {
        val b = notificationBuilder(c).setContentTitle(c.getString(R.string.alerts_question)).setContentText(a.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(a.text)).setAutoCancel(false)
        a.options.take(3).forEachIndexed { i, label ->
            val tap = Intent(c, AnswerReceiver::class.java).putExtra(EXTRA_QID, a.qid).putExtra(EXTRA_INDEX, i).putExtra(EXTRA_NOTIFY, notifyId(a))
            b.addAction(0, label, PendingIntent.getBroadcast(c, notifyId(a) * 4 + i, tap, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }
        return b.build()
    }

    // ---------------------------------------------------------------- answering

    /** Posts the answer; [done] gets the line to show on the main thread. */
    fun answer(c: Context, qid: String, index: Int, done: (String) -> Unit) {
        val app = c.applicationContext
        Thread({
            val line = try {
                val s = SettingsManager.getInstance(app)
                val body = JSONObject().put("qid", qid).put("index", index).toString()
                // Often run inside a goAsync() receiver, which has about 10 s: the shared client's 70 s read timeout is capped.
                client.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
                    .newCall(builder(s, "/v1/alerts/answer").post(body.toRequestBody(JSON)).build()).execute().use { r ->
                    val o = JSONObject(r.body?.string() ?: "{}")
                    val label = o.optString("label")
                    when (o.optString("status")) {
                        "ok" -> { markAnswered(app, qid, label); app.getString(R.string.alerts_answered, label) }
                        "duplicate" -> { markAnswered(app, qid, label); app.getString(R.string.alerts_already, label) }
                        "expired" -> app.getString(R.string.alerts_expired)
                        else -> app.getString(R.string.alerts_unknown)
                    }
                }
            } catch (e: Exception) {
                AppLogger.w(TAG, "answer not sent: ${e.javaClass.simpleName}")
                app.getString(R.string.alerts_not_sent)
            }
            AppLogger.i(TAG, "Question $qid: $line")
            main.post { done(line); onChanged?.invoke() }
        }, "alerts-answer").start()
    }

    private fun markAnswered(c: Context, qid: String, label: String) {
        update(c) { list -> list.map { if (it.qid == qid) it.copy(answered = label.ifBlank { "answered" }) else it } }
    }

    /** The Reply box on an alert: the text goes to the voice service as a typed turn, with the alert quoted. */
    class ReplyReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val reply = androidx.core.app.RemoteInput.getResultsFromIntent(intent)?.getCharSequence(EXTRA_REPLY)?.toString()?.trim()
            context.getSystemService(NotificationManager::class.java)?.cancel(intent.getIntExtra(EXTRA_NOTIFY, 0))
            if (reply.isNullOrEmpty()) return
            AppLogger.i(TAG, "Alert reply typed on the notification (${reply.length} chars)")
            val turn = Alerts.replyText(intent.getStringExtra(EXTRA_TEXT).orEmpty(), reply)
            context.startService(Intent(context, app.wakelark.service.VoiceService::class.java)
                .setAction(app.wakelark.service.VoiceService.ACTION_TYPED_TURN).putExtra(app.wakelark.service.VoiceService.EXTRA_TYPED_TEXT, turn))
        }
    }

    class AnswerReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val qid = intent.getStringExtra(EXTRA_QID) ?: return
            val index = intent.getIntExtra(EXTRA_INDEX, -1)
            val id = intent.getIntExtra(EXTRA_NOTIFY, 0)
            val pending = goAsync()
            answer(context, qid, index) { line ->
                val nm = context.getSystemService(NotificationManager::class.java)
                nm?.cancel(id)
                post(context, id, notificationBuilder(context, loud = false).setContentTitle(line).setTimeoutAfter(15_000L).build())
                pending.finish()
            }
        }
    }
}

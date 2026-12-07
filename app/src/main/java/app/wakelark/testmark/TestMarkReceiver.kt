package app.wakelark.testmark

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger
import app.wakelark.util.BuildInfo
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * A tap on Pass, Fail or Skip in the test card notification: posts the mark to the bridge (the same turn a
 * spoken "pass" is), then shows the next step from the bridge's answer. Not exported; only the notification's own
 * PendingIntent reaches it. Logs one line per tap and one for the outcome.
 */
class TestMarkReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = TestMarkRequest.Result.of(intent.getStringExtra(TestMarkNotifier.EXTRA_RESULT)) ?: return
        val card = intent.getStringExtra(TestMarkNotifier.EXTRA_CARD)
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try { send(app, result, card) } finally { pending.finish() }
        }.start()
    }

    private fun send(app: Context, result: TestMarkRequest.Result, card: String?) {
        AppLogger.i(TAG, "mark tapped: ${result.word}")
        val s = SettingsManager.getInstance(app)
        val url = s.getServerUrl()
        if (url.isBlank()) return TestMarkNotifier.onTapFailed(app, "No server is set.", card)
        try {
            client.newCall(TestMarkRequest.request(url, s.getApiToken(), result, BuildInfo.LABEL)).execute().use { resp ->
                val text = TestMarkRequest.replyText(resp.body?.string().orEmpty())
                AppLogger.i(TAG, "mark ${result.word} sent: HTTP ${resp.code}, reply \"${text.take(80)}\"")
                if (!resp.isSuccessful) return TestMarkNotifier.onTapFailed(app, "The server answered ${resp.code}.", card)
                TestMarkNotifier.onReply(app, text, card)
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "mark ${result.word} failed: ${e.javaClass.simpleName}")
            TestMarkNotifier.onTapFailed(app, "The server did not answer.", card)
        }
    }

    companion object {
        private const val TAG = "TestMark"
        private val client by lazy { OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build() }
    }
}

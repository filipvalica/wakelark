package app.wakelark.texts

import android.content.Context
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Posts [InboxReport] records to the server (POST /v1/inbox), and asks it to delete them
 * (POST /v1/inbox/clear). Fire-and-forget on OkHttp's own threads, like DiagUploader, so
 * it never holds up the voice flow; a failed post is dropped, not retried. Failures are
 * logged without content or sender: the debug log can be uploaded too.
 */
object InboxUploader {
    private const val TAG = "InboxUploader"
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    fun message(context: Context, t: TextReplyFlow.IncomingText) {
        val s = SettingsManager.getInstance(context)
        InboxReport.arrival(s.isShareMessages(), t)?.let { post(s, "/v1/inbox", it, "message") }
    }

    fun status(context: Context, t: TextReplyFlow.IncomingText, outcome: TextReplyFlow.Outcome) {
        val s = SettingsManager.getInstance(context)
        InboxReport.status(s.isShareMessages(), t, outcome)?.let { post(s, "/v1/inbox", it, "status ${outcome.wire}") }
    }

    /** [done] gets true when the server confirmed the delete. Runs on an OkHttp thread. */
    fun clear(context: Context, done: (Boolean) -> Unit) {
        val s = SettingsManager.getInstance(context)
        val base = s.getServerUrl()
        if (base.isBlank()) { done(false); return }
        try {
            client.newCall(request(s, "/v1/inbox/clear", "{}")).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    AppLogger.w(TAG, "inbox clear failed: ${e.javaClass.simpleName}")
                    done(false)
                }
                override fun onResponse(call: Call, response: Response) {
                    response.use { done(it.isSuccessful) }
                }
            })
        } catch (e: Exception) {
            AppLogger.w(TAG, "inbox clear failed: ${e.javaClass.simpleName}")
            done(false)
        }
    }

    private fun post(s: SettingsManager, path: String, record: Map<String, Any?>, what: String) {
        if (s.getServerUrl().isBlank()) return
        val body = JSONObject().apply { record.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } }.toString()
        try {
            client.newCall(request(s, path, body)).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    AppLogger.w(TAG, "inbox $what not sent: ${e.javaClass.simpleName}")
                }
                override fun onResponse(call: Call, response: Response) {
                    response.use { if (!it.isSuccessful) AppLogger.w(TAG, "inbox $what refused: HTTP ${it.code}") }
                }
            })
        } catch (e: Exception) {
            AppLogger.w(TAG, "inbox $what not sent: ${e.javaClass.simpleName}")
        }
    }

    /** Same address and optional token as the conversation requests (AssistantApiClient). */
    private fun request(s: SettingsManager, path: String, json: String): Request {
        val token = s.getApiToken()
        return Request.Builder()
            .url("${s.getServerUrl().trimEnd('/')}$path")
            .post(json.toRequestBody("application/json".toMediaType()))
            .addHeader("x-app-version", app.wakelark.util.BuildInfo.LABEL)
            .also { if (token.isNotBlank()) it.addHeader("Authorization", "Bearer $token") }
            .build()
    }
}

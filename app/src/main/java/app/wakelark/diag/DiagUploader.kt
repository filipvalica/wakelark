package app.wakelark.diag

import app.wakelark.util.AppLogger
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Ships new in-app log lines to the server (POST /v1/diag) after every turn and every
 * 20 s, so whoever runs the server can see what the phone saw without exporting
 * anything. Off by default (Settings, Diagnostics, "Send debug log to server"); the log
 * can contain what the user said. Fire-and-forget: a failed upload is retried with the
 * next batch, never surfaced to the user.
 */
object DiagUploader {
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var uploadedThrough = 0L

    /** Mirrors SettingsManager.isDiagUpload(); set at startup and when the switch changes. */
    @Volatile
    var enabled = false

    /**
     * The API token from Settings, sent as a Bearer header like every other request. Without
     * it a server that requires a token refused every upload (found 2026-10-29 while writing
     * the repo's server). Set at startup, on Save, and with each periodic upload.
     */
    @Volatile
    var token = ""

    fun upload(baseUrl: String, reason: String) {
        if (!enabled || baseUrl.isBlank()) return
        val since = uploadedThrough
        val entries = AppLogger.buffer.getAll().filter { it.timestamp > since }
        if (entries.isEmpty()) return
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US)
        val lines = JSONArray()
        entries.forEach { lines.put("${sdf.format(Date(it.timestamp))} ${it.level.name[0]} [${it.tag}] ${it.message}") }
        // The build rides on every upload (v67), so the log says which version a screenshot or a fault came from.
        val body = JSONObject().put("reason", "$reason app=${app.wakelark.util.BuildInfo.LABEL}").put("lines", lines).toString()
        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/v1/diag")
            .post(body.toRequestBody("application/json".toMediaType()))
            .also { val t = token; if (t.isNotBlank()) it.addHeader("Authorization", "Bearer $t") }
            .build()
        val newest = entries.last().timestamp
        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                android.util.Log.w("DiagUploader", "diag upload failed: ${e.message}")
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!it.isSuccessful) android.util.Log.w("DiagUploader", "diag upload refused: HTTP ${it.code}")
                    if (it.isSuccessful && newest > uploadedThrough) uploadedThrough = newest
                }
            }
        })
    }
}

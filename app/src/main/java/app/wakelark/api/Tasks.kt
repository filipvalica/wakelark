package app.wakelark.api

import app.wakelark.util.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Tasks from the server's plug-in source (server/wakelark_bridge/tasks.py). `GET /v1/tasks` answers
 * `{enabled, source, tasks, error?}`; the Tasks screen and its drawer entry exist only while it says enabled, and an older
 * server without the route (404) or an unreachable one hides them silently. `POST /v1/tasks/<id>/note` and `/done` answer
 * `{ok, error}`; a refusal carries the source's own words and is shown, never dropped. While test mode is on the request carries
 * the run id, so the server answers from its fixture and never from the real source.
 */
object Tasks {
    private const val TAG = "Tasks"

    data class Task(
        val id: String, val title: String, val status: String, val due: String?, val priority: String?,
        val waitingOnYou: Boolean, val decision: String?, val updated: String?,
    )

    /** [error] is the source's refusal to list; [tasks] is then empty. */
    data class Loaded(val enabled: Boolean, val source: String?, val tasks: List<Task>, val error: String? = null)

    /** The sorts the screen offers, as stored in settings, with their labels in [labelOf]. */
    val SORTS = listOf("due", "priority", "waiting", "updated")

    /** Whether the last answer said enabled: the drawer shows the entry from this and refreshes it. */
    @Volatile var available = false

    /** Test mode only (adb `tasks off|old|on`): off = the server says disabled, old = no such route, on = the real answer. */
    @Volatile var testMode = "on"

    fun effectiveMode(): String = if (app.wakelark.testmode.TestMode.runId() == null) "on" else testMode

    fun parse(body: String): Loaded? = try {
        val o = JSONObject(body)
        val a = o.optJSONArray("tasks")
        val rows = (0 until (a?.length() ?: 0)).mapNotNull { i ->
            val t = a!!.optJSONObject(i) ?: return@mapNotNull null
            val id = t.optString("id")
            if (id.isEmpty()) null else Task(
                id, t.optString("title").ifBlank { "(untitled)" }, t.optString("status"), t.optString("due").takeIf { it.isNotEmpty() && !t.isNull("due") },
                t.optString("priority").takeIf { it.isNotEmpty() && !t.isNull("priority") }, t.optBoolean("waiting_on_you"),
                t.optString("decision").takeIf { it.isNotEmpty() && !t.isNull("decision") }, t.optString("updated").takeIf { it.isNotEmpty() && !t.isNull("updated") },
            )
        }
        Loaded(o.optBoolean("enabled"), o.optString("source").takeIf { it.isNotEmpty() && !o.isNull("source") }, rows, o.optString("error").takeIf { it.isNotEmpty() })
    } catch (_: Exception) { null }

    private fun prio(t: Task) = when (t.priority) { "high" -> 0; "med" -> 1; "low" -> 2; else -> 3 }

    /** Due date first (none last), priority, waiting on you first, or most recently updated; the same orders as the server's. */
    fun sorted(tasks: List<Task>, by: String): List<Task> {
        val due = compareBy<Task>({ it.due == null }, { it.due.orEmpty() })
        return when (by) {
            "priority" -> tasks.sortedWith(compareBy<Task> { prio(it) }.then(due))
            "waiting" -> tasks.sortedWith(compareBy<Task> { !it.waitingOnYou }.then(due).thenBy { prio(it) })
            "updated" -> tasks.sortedByDescending { it.updated.orEmpty() }
            else -> tasks.sortedWith(due.thenBy { prio(it) })
        }
    }

    private fun builder(url: String, token: String) = Request.Builder().url(url).also {
        if (token.isNotBlank()) it.addHeader("Authorization", "Bearer $token")
        app.wakelark.testmode.TestMode.runId()?.let { run -> it.addHeader(app.wakelark.testmode.TestModeHeader.HEADER, run) }
    }

    fun listRequest(baseUrl: String, token: String): Request = builder(baseUrl.trimEnd('/') + "/v1/tasks", token).get().build()

    /** [verb] is "note" or "done"; the id goes in as one path segment, so nothing in it can change the route. */
    fun writeRequest(baseUrl: String, token: String, id: String, verb: String, text: String = ""): Request {
        val url = baseUrl.trimEnd('/').toHttpUrl().newBuilder().addPathSegments("v1/tasks").addPathSegment(id).addPathSegment(verb).build()
        return builder(url.toString(), token).post(JSONObject().put("text", text).toString().toRequestBody("application/json".toMediaType())).build()
    }

    /** The write's answer as the error to show, or null when it worked. */
    fun parseWrite(body: String): String? = try {
        val o = JSONObject(body)
        if (o.optBoolean("ok")) null else o.optString("error").ifBlank { "refused" }
    } catch (_: Exception) { "unreadable answer from the server" }

    private val http by lazy { OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build() }

    /** The list, or null when the server has no tasks route, cannot be reached or answered something else: the section then stays hidden. */
    suspend fun load(baseUrl: String, token: String): Loaded? = withContext(Dispatchers.IO) {
        val mode = effectiveMode()
        val out = when {
            baseUrl.isBlank() || mode == "old" -> null
            mode == "off" -> Loaded(false, null, emptyList())
            else -> try {
                http.newCall(listRequest(baseUrl, token)).execute().use { r -> if (r.isSuccessful) parse(r.body?.string().orEmpty()) else null }
            } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e }
            catch (_: Exception) { null }
        }
        available = out?.enabled == true
        out
    }

    /** Marks [id] done, or adds [text] as a note ([verb] "done" or "note"). Null when it worked, else the error to show. Logged for the rig. */
    suspend fun write(baseUrl: String, token: String, id: String, verb: String, text: String = ""): String? = withContext(Dispatchers.IO) {
        val err = try {
            http.newCall(writeRequest(baseUrl, token, id, verb, text)).execute().use { r ->
                val body = r.body?.string().orEmpty()
                if (r.isSuccessful) parseWrite(body) else "the server answered ${r.code}"
            }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e }
        catch (e: Exception) { "could not reach the server" }
        AppLogger.i(TAG, "Task $verb: $id " + (err?.let { "refused: $it" } ?: "ok"))
        err
    }

    fun logLoaded(l: Loaded) = AppLogger.i(TAG, l.error?.let { "Tasks load failed: $it (${l.source})" } ?: "Tasks loaded: ${l.tasks.size} (${l.source})")
}

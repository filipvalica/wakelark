package app.wakelark.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Skill profiles. The server lists what its backend offers at
 * `GET /v1/profiles` as `[{name, description, model}]`; the Skills screen shows them, and a tap makes one [active]: its name
 * goes out as OpenResponses `metadata.profile` on every turn (AssistantApiClient.buildSseRequest) and the chat header shows it.
 * It stays through the end of a wake conversation (the server keeps the skill until idle) and clears on a new session or when the
 * server's response carries `metadata.profile` empty ([endedBy]): the server sends it empty when it ended a skill the phone named. An empty list or a failed call leaves the Skills entry hidden.
 */
object Profiles {
    data class Profile(val name: String, val description: String, val model: String)

    /** The profile the next turns run under, or null. Read by the request builder and the chat header. */
    val active = MutableStateFlow<String?>(null)

    @Volatile var cached: List<Profile> = emptyList()
    @Volatile private var fetchedAt = 0L

    fun select(name: String?) {
        active.value = name?.trim()?.takeIf { it.isNotEmpty() }
        app.wakelark.util.AppLogger.i(TAG, active.value?.let { "Profile on: $it" } ?: "Profile off")
    }

    /** [why] goes in the log line the test rig reads: "new session" or "ended by the server". */
    fun clear(why: String) {
        if (active.value == null) return
        active.value = null
        app.wakelark.util.AppLogger.i(TAG, "Profile off ($why)")
    }

    private const val TAG = "Profiles"

    fun request(baseUrl: String, token: String): Request = Request.Builder()
        .url(baseUrl.trimEnd('/') + "/v1/profiles")
        .also { if (token.isNotBlank()) it.addHeader("Authorization", "Bearer $token") }
        .get().build()

    /** The list, or null when the body is not a JSON array. Rows without a name are dropped. */
    fun parse(body: String): List<Profile>? = try {
        val a = JSONArray(body)
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val name = o.optString("name").trim()
            if (name.isEmpty()) null else Profile(name, o.optString("description").trim(), o.optString("model").trim())
        }
    } catch (_: Exception) { null }

    /**
     * True when a response event says the profile ended: its `metadata` (top level or under `response`) has a `profile`
     * key that is empty or null. A response without the key says nothing.
     */
    fun endedBy(data: String): Boolean = try {
        val root = JSONObject(data)
        val meta = root.optJSONObject("metadata") ?: root.optJSONObject("response")?.optJSONObject("metadata")
        meta != null && meta.has("profile") && meta.optString("profile", "").isBlank()
    } catch (_: Exception) { false }

    private val http by lazy { OkHttpClient.Builder().callTimeout(6, TimeUnit.SECONDS).build() }

    /** Fetches the list (at most every 30 s unless [force]) into [cached]; a failure empties it, so the entry hides. */
    suspend fun refresh(baseUrl: String, token: String, force: Boolean = false): List<Profile> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (baseUrl.isBlank()) { cached = emptyList(); return@withContext cached }
        if (!force && now - fetchedAt < 30_000L) return@withContext cached
        fetchedAt = now
        cached = try {
            http.newCall(request(baseUrl, token)).execute().use { r -> if (r.isSuccessful) parse(r.body?.string().orEmpty()) else null }.orEmpty()
        } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e }
        catch (_: Exception) { emptyList() }
        cached
    }
}

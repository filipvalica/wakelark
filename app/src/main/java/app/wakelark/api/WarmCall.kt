package app.wakelark.api

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * The warm-up call: `POST /v1/warm` asks the server to have its assistant process ready, so the
 * first reply of a conversation does not pay the 7 to 10 s start of that process.
 * It also opens the connection the first turn will use.
 *
 * [Policy] decides when to call (at most once a minute, only with a server set and a reason);
 * [Timing] writes the app log lines that compare the first turn after a start with the others.
 * Everything here is pure so it runs in JVM tests.
 */
object WarmCall {
    enum class Reason(val label: String) { APP_START("app start"), VOICE_MODE("voice mode armed"), NETWORK("network regained"), WAKE("wake phrase heard") }

    /** One call per minute, whatever the reason; the server enforces the same limit per client. */
    class Policy(private val minGapMs: Long = MIN_GAP_MS) {
        private var lastAt = Long.MIN_VALUE

        /** True (and recorded) when a call may go out now. */
        @Synchronized
        fun allow(nowMs: Long, serverSet: Boolean): Boolean {
            if (!serverSet) return false
            if (lastAt != Long.MIN_VALUE && nowMs - lastAt in 0 until minGapMs) return false
            lastAt = nowMs
            return true
        }
    }

    /** True when the link came back: it was not healthy before and is now. The first healthy check after a start counts. */
    fun networkRegained(wasHealthy: Boolean, isHealthy: Boolean): Boolean = !wasHealthy && isHealthy

    fun request(baseUrl: String, token: String, previousResponseId: String?): Request {
        val body = JSONObject().also { if (!previousResponseId.isNullOrBlank()) it.put("previous_response_id", previousResponseId) }
        return Request.Builder()
            .url(baseUrl.trimEnd('/') + "/v1/warm")
            .also { if (token.isNotBlank()) it.addHeader("Authorization", "Bearer $token") }
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
    }

    /** The server's `state` word (started, running, spare, busy, recent, failed), or "unknown" for anything else. */
    fun stateOf(body: String): String =
        Regex("\"state\"\\s*:\\s*\"([a-z]+)\"").find(body)?.groupValues?.get(1) ?: "unknown"

    const val MIN_GAP_MS = 60_000L

    /**
     * What the first reply cost, for the app log. The first turn after a start is the one that was
     * 7 to 10 s; the line says whether a warm call went out before it and how long before, so the
     * log shows the difference without a separate test (owner request 2026-10-29).
     */
    object Timing {
        /** [firstTextMs]: from sending the request to the first reply text. [warm]: the server's state word, null if no warm call finished. */
        fun line(firstOfSession: Boolean, firstTextMs: Long, warm: String?, warmAgoMs: Long?): String {
            val kind = if (firstOfSession) "First turn after start" else "Turn"
            val w = when {
                warm == null -> "no warm call"
                warmAgoMs == null -> "warm call $warm"
                else -> "warm call $warm ${warmAgoMs / 1000}s earlier"
            }
            return "$kind: first reply text after ${firstTextMs}ms ($w)"
        }
    }
}

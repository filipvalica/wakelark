package app.wakelark.testmark

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * The mark as the bridge already takes it: a turn whose words are "pass", "fail" or "skip". While a card
 * runs, the bridge answers that turn itself (cardroute.py -> walkthrough.py mark) and writes results.jsonl,
 * so a tap on the notification and a spoken "pass" end in the same place. Pure, so it runs in JVM tests.
 */
object TestMarkRequest {
    enum class Result(val word: String) { PASS("pass"), FAIL("fail"), SKIP("skip");
        companion object { fun of(word: String?) = entries.firstOrNull { it.word == word } }
    }

    const val USER = "testmark"

    fun body(result: Result): String = JSONObject()
        .put("model", "default").put("input", result.word).put("stream", true).put("user", USER).toString()

    fun request(baseUrl: String, token: String, result: Result, appVersion: String): Request = Request.Builder()
        .url(baseUrl.trimEnd('/') + "/v1/responses")
        .addHeader("Accept", "text/event-stream")
        .addHeader("x-app-version", appVersion)
        .also { if (token.isNotBlank()) it.addHeader("Authorization", "Bearer $token") }
        .post(body(result).toRequestBody("application/json".toMediaType()))
        .build()

    /** The reply text of a streamed answer: the `delta` strings of its `response.output_text.delta` events, joined. */
    fun replyText(sse: String): String {
        val sb = StringBuilder()
        for (line in sse.lineSequence()) {
            if (!line.startsWith("data:") || !line.contains("\"delta\"")) continue
            try {
                val d = JSONObject(line.removePrefix("data:").trim()).opt("delta")
                if (d is String) sb.append(d)
            } catch (_: Exception) { }
        }
        return sb.toString().trim()
    }
}

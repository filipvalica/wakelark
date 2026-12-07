package app.wakelark.state

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** `POST /v1/state` with the same bearer token as every other call. */
object PhoneStateRequest {
    fun request(baseUrl: String, token: String, body: String): Request =
        Request.Builder()
            .url(baseUrl.trimEnd('/') + "/v1/state")
            .also { if (token.isNotBlank()) it.addHeader("Authorization", "Bearer $token") }
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()

    /** True when the response header says the server's copy is not the one the phone holds. */
    fun isStale(headerValue: String?): Boolean = headerValue?.trim().equals("stale", ignoreCase = true)

    const val HASH_HEADER = "x-state-hash"
    const val STALE_HEADER = "x-phone-state"
}

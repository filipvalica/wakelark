package app.wakelark.api

import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/**
 * The server's /health check, shared by ConnectionMonitor (every 30 s, saved settings) and the
 * guided setup's "Test connection" (an address that is only typed, not saved yet).
 *
 * The setup needs more than ConnectionMonitor's "Error: <exception text>": a new user can act
 * on "nothing is listening on that port" but not on "failed to connect to /192.168.1.20 (port
 * 8091) from /:: (port 0) after 5000ms". [classify] and [message] are pure so each
 * failure's wording is tested.
 */
object HealthProbe {
    enum class Failure {
        /** The address does not make a URL. */
        BAD_ADDRESS,
        /** DNS: the name does not resolve. */
        UNKNOWN_HOST,
        /** The host answered, but nothing listens on that port. */
        REFUSED,
        /** No answer at all: wrong network, Tailscale off, or the host is down. */
        UNREACHABLE,
        /** Connected, but no reply within the timeout. */
        SLOW,
        /** TLS failed, usually https typed for a plain http server. */
        TLS,
        /** 401 or 403 from a proxy in front of the server. */
        AUTH,
        /** It answered, but it is not the voice server (no /health, or not its reply). */
        NOT_VOICE_SERVER,
        /** The server answered with another error status. */
        SERVER_ERROR,
        OTHER,
    }

    sealed class Result {
        data class Ok(val ms: Long) : Result()
        data class Failed(val failure: Failure, val httpCode: Int = 0) : Result()
    }

    fun request(url: String, token: String): Request = Request.Builder()
        .url("$url/health")
        .also { if (token.isNotBlank()) it.addHeader("Authorization", "Bearer $token") }
        .get()
        .build()

    /** The voice bridge answers /health with {"ok": true, ...}. Regex, not org.json, so it stays testable on the JVM. */
    fun looksLikeVoiceServer(body: String): Boolean = Regex("\"ok\"\\s*:\\s*true").containsMatchIn(body)

    fun fromHttp(code: Int, body: String, ms: Long): Result = when {
        code in 200..299 -> if (looksLikeVoiceServer(body)) Result.Ok(ms) else Result.Failed(Failure.NOT_VOICE_SERVER, code)
        code == 401 || code == 403 -> Result.Failed(Failure.AUTH, code)
        code == 404 -> Result.Failed(Failure.NOT_VOICE_SERVER, code)
        else -> Result.Failed(Failure.SERVER_ERROR, code)
    }

    fun classify(e: Throwable): Failure {
        val chain = generateSequence(e) { it.cause }.take(8).toList()
        fun has(test: (Throwable) -> Boolean) = chain.any(test)
        fun says(text: String) = chain.any { it.message?.contains(text, ignoreCase = true) == true }
        return when {
            has { it is IllegalArgumentException } -> Failure.BAD_ADDRESS
            has { it is UnknownHostException } -> Failure.UNKNOWN_HOST
            has { it is SSLException } -> Failure.TLS
            has { it is NoRouteToHostException } -> Failure.UNREACHABLE
            says("refused") -> Failure.REFUSED
            // Android: "failed to connect to /host (port N) ... after Nms" is a connect timeout.
            says("connect timed out") || says("failed to connect") -> Failure.UNREACHABLE
            has { it is ConnectException } -> Failure.REFUSED
            has { it is SocketTimeoutException } -> Failure.SLOW
            else -> Failure.OTHER
        }
    }

    /**
     * One line the user can act on. A pass only means the server answered; it does not prove the
     * token was accepted (a server may leave /health open), so with [tokenSet] the line says
     * where a wrong token would show instead.
     */
    fun message(r: Result, tokenSet: Boolean): String = when (r) {
        is Result.Ok -> "Connected: the voice server answered in ${r.ms} ms." +
            if (tokenSet) " A pass means the server answered. If the token is wrong, the first request shows an error." else ""
        is Result.Failed -> when (r.failure) {
            Failure.BAD_ADDRESS -> "That is not an address. Type a host name or IP, with the port, for example 192.168.1.20:8091."
            Failure.UNKNOWN_HOST -> "That name was not found. Check the spelling; a Tailscale name needs Tailscale running on this phone."
            Failure.REFUSED -> "The computer answered, but nothing is listening on that port. Is the voice server running, and is the port right?"
            Failure.UNREACHABLE -> "No answer from that address. Check that this phone is on the same network as the server, or on Tailscale."
            Failure.SLOW -> "The server accepted the connection but did not answer in time. It may be busy or starting up; try again."
            Failure.TLS -> "The secure connection failed. If the server uses plain http, type http:// in front of the address."
            Failure.AUTH -> "The server refused the token (HTTP ${r.httpCode}). Check it, or leave it blank if the server does not use one."
            Failure.NOT_VOICE_SERVER -> "Something answered, but it is not the voice server. Check the port."
            Failure.SERVER_ERROR -> "The server answered with an error (HTTP ${r.httpCode}). Its log should say why."
            Failure.OTHER -> "The test failed. Check the address and that the server is running."
        }
    }

    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
    }

    /** Blocking: call off the main thread. [url] is a resolved base URL (SettingsManager.resolveBaseUrl). */
    fun check(url: String, token: String): Result {
        if (url.isBlank()) return Result.Failed(Failure.BAD_ADDRESS)
        val started = System.currentTimeMillis()
        return try {
            client.newCall(request(url, token)).execute().use { resp ->
                val body = resp.body?.string().orEmpty().take(4096)
                fromHttp(resp.code, body, System.currentTimeMillis() - started)
            }
        } catch (e: Exception) {
            Result.Failed(classify(e))
        }
    }
}

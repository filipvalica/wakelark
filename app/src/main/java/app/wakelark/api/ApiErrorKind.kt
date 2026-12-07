package app.wakelark.api

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.cancellation.CancellationException

/** The server answered with an HTTP error status. Keeps the code, which the message text used to bury. */
class HttpFailure(val code: Int, message: String) : IOException(message)

/**
 * Why a request to the server failed, so the spoken line can say what actually happened.
 *
 * Every failure used to be read out as "I lost the connection to the server", including
 * HTTP 5xx answers and slow replies, where the connection was fine and the server was not
 * (2026-10-28 review of the error line). The kinds below each get their own line.
 */
enum class ApiErrorKind {
    /** No network, DNS failure, connection refused or dropped. */
    NETWORK,
    /** The server answered with a 5xx (or another status it should not have sent), or reported the response failed. */
    SERVER,
    /** Connected, but no answer arrived in time. */
    TIMEOUT,
    /** 401 or 403: the server refused the app's token. */
    AUTH,
    /** The request was cancelled by the app itself (service shutting down, a newer turn). Nothing to say. */
    CANCELLED;

    companion object {
        // A retry will fail while the server is down, so these end with when to try again, not "say that again"
        // (END-8). None sends the driver to the screen except the token, which says to wait until he stops.
        const val NETWORK_LINE = "I can't reach the server. Try again in a minute."
        const val SERVER_LINE = "The server had a problem. Try again in a minute."
        const val TIMEOUT_LINE = "The server took too long. Say that again?"
        const val AUTH_LINE = "The server turned the app away. Fix the token in Settings when you stop."

        /** The line asks him to try later, so the conversation ends instead of reopening the mic for a retry that will fail. */
        fun endsConversation(kind: ApiErrorKind): Boolean = kind == NETWORK || kind == SERVER || kind == AUTH

        fun fromHttp(code: Int): ApiErrorKind = when (code) {
            401, 403 -> AUTH
            408 -> TIMEOUT
            else -> SERVER
        }

        /** Classify a failure by its exception, or by the HTTP status inside it. */
        fun classify(e: Throwable): ApiErrorKind {
            val chain = generateSequence(e) { it.cause }.take(8).toList()
            chain.firstNotNullOfOrNull { it as? HttpFailure }?.let { return fromHttp(it.code) }
            if (chain.any { it is CancellationException }) return CANCELLED
            if (chain.any { it is UnknownHostException || it is ConnectException || it is NoRouteToHostException }) return NETWORK
            // A connect timeout never reached the server: that is the network, not a slow server.
            // Android's text is "failed to connect to /host (port N) ... after Nms" (phone log).
            if (chain.any { m -> m.message?.let { it.contains("connect timed out", true) || it.contains("failed to connect", true) } == true }) return NETWORK
            if (chain.any { it is SocketTimeoutException || it is InterruptedIOException }) return TIMEOUT
            return classify(e.message)
        }

        /** Classify by message text only, for the events that carry no exception. */
        fun classify(message: String?): ApiErrorKind {
            val m = message.orEmpty()
            Regex("^HTTP (\\d{3})\\b").find(m)?.let { return fromHttp(it.groupValues[1].toInt()) }
            return when {
                m.contains("connect timed out", ignoreCase = true) || m.contains("failed to connect", ignoreCase = true) -> NETWORK
                m.contains("timed out", ignoreCase = true) || m.contains("timeout", ignoreCase = true) -> TIMEOUT
                m.equals("Response failed", ignoreCase = true) -> SERVER
                else -> NETWORK
            }
        }

        /**
         * The line spoken for a failed turn, or null when nothing should be said.
         *
         * [healthCheckFailing] is the app's own /health ping: on 2026-10-26 16:25 a reply timed
         * out in a mobile dead spot, where "the server took too long" would have blamed the
         * server for the phone's signal. When the ping is failing too, a timeout is read as
         * the connection.
         */
        fun spokenLine(kind: ApiErrorKind, healthCheckFailing: Boolean = false): String? = when (kind) {
            NETWORK -> NETWORK_LINE
            SERVER -> SERVER_LINE
            TIMEOUT -> if (healthCheckFailing) NETWORK_LINE else TIMEOUT_LINE
            AUTH -> AUTH_LINE
            CANCELLED -> null
        }
    }
}

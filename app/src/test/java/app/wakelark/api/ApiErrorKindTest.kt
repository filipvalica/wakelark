package app.wakelark.api

import app.wakelark.api.ApiErrorKind.AUTH
import app.wakelark.api.ApiErrorKind.CANCELLED
import app.wakelark.api.ApiErrorKind.NETWORK
import app.wakelark.api.ApiErrorKind.SERVER
import app.wakelark.api.ApiErrorKind.TIMEOUT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.cancellation.CancellationException

class ApiErrorKindTest {
    @Test
    fun httpStatusPicksTheKind() {
        assertEquals(SERVER, ApiErrorKind.classify(HttpFailure(503, "HTTP 503: Service Unavailable")))
        assertEquals(SERVER, ApiErrorKind.classify(HttpFailure(500, "HTTP 500: Internal Server Error")))
        assertEquals(AUTH, ApiErrorKind.classify(HttpFailure(401, "HTTP 401: Unauthorized")))
        assertEquals(AUTH, ApiErrorKind.fromHttp(403))
        assertEquals(SERVER, ApiErrorKind.fromHttp(404))
        // The 4xx branch emits only the message text; the code is read back out of it.
        assertEquals(AUTH, ApiErrorKind.classify("HTTP 403: Forbidden | body={}"))
        assertEquals(SERVER, ApiErrorKind.classify("HTTP 502: Bad Gateway"))
    }

    @Test
    fun noNetworkIsTheConnectionLine() {
        assertEquals(NETWORK, ApiErrorKind.classify(UnknownHostException("Unable to resolve host \"example.test\"")))
        assertEquals(NETWORK, ApiErrorKind.classify(ConnectException("Failed to connect to /10.0.0.2:8000")))
        assertEquals(NETWORK, ApiErrorKind.classify(IOException("Connection lost", ConnectException("refused"))))
        // A connect timeout never reached the server.
        assertEquals(NETWORK, ApiErrorKind.classify(SocketTimeoutException("connect timed out")))
        // Android's wording for the same failure (phone log, 2026-10-27).
        assertEquals(NETWORK, ApiErrorKind.classify(SocketTimeoutException("failed to connect to /10.0.0.2 (port 8091) from /10.0.0.5 (port 40122) after 10000ms")))
        assertEquals(NETWORK, ApiErrorKind.classify(IOException("unexpected end of stream")))
    }

    @Test
    fun slowServerIsATimeout() {
        assertEquals(TIMEOUT, ApiErrorKind.classify(SocketTimeoutException("timeout")))
        assertEquals(TIMEOUT, ApiErrorKind.classify(IOException("Read timed out", SocketTimeoutException("Read timed out"))))
        assertEquals(TIMEOUT, ApiErrorKind.classify("Stream timed out"))
    }

    @Test
    fun cancelledSaysNothing() {
        // 2026-10-28 20:25:23 "retries exhausted - AssistantApiClient closed": the app tearing down.
        assertEquals(CANCELLED, ApiErrorKind.classify(CancellationException("AssistantApiClient closed")))
        assertNull(ApiErrorKind.spokenLine(CANCELLED))
    }

    @Test
    fun serverFailureEventIsServer() {
        assertEquals(SERVER, ApiErrorKind.classify("Response failed"))
    }

    @Test
    fun linesPerKind() {
        assertEquals("I can't reach the server. Try again in a minute.", ApiErrorKind.spokenLine(NETWORK))
        assertEquals("The server had a problem. Try again in a minute.", ApiErrorKind.spokenLine(SERVER))
        assertEquals("The server took too long. Say that again?", ApiErrorKind.spokenLine(TIMEOUT))
        assertEquals("The server turned the app away. Fix the token in Settings when you stop.", ApiErrorKind.spokenLine(AUTH))
    }

    @Test
    fun noLineSendsTheDriverToTheApp() {
        for (kind in ApiErrorKind.entries) {
            val line = ApiErrorKind.spokenLine(kind) ?: continue
            assertFalse(line, line.contains("open the app", ignoreCase = true))
            assertFalse(line, line.contains('\u2014'))
        }
    }

    @Test
    fun aDownServerEndsTheConversationButASlowOneAllowsARetry() {
        assertTrue(ApiErrorKind.endsConversation(NETWORK))
        assertTrue(ApiErrorKind.endsConversation(SERVER))
        assertTrue(ApiErrorKind.endsConversation(AUTH))
        assertFalse(ApiErrorKind.endsConversation(TIMEOUT))
        assertFalse(ApiErrorKind.endsConversation(CANCELLED))
    }

    @Test
    fun timeoutWithTheHealthCheckFailingIsTheConnection() {
        // 2026-10-26 16:25: a reply timed out in a mobile dead spot; blaming the server was wrong.
        assertEquals(ApiErrorKind.NETWORK_LINE, ApiErrorKind.spokenLine(TIMEOUT, healthCheckFailing = true))
        // A 5xx is still the server even when a ping also failed.
        assertEquals(ApiErrorKind.SERVER_LINE, ApiErrorKind.spokenLine(SERVER, healthCheckFailing = true))
    }

    @Test
    fun errorEventDefaultsToTheMessageKind() {
        assertEquals(SERVER, AssistantApiClient.ApiEvent.Error("HTTP 503: Service Unavailable").kind)
        assertEquals(TIMEOUT, AssistantApiClient.ApiEvent.Error("Stream timed out").kind)
        assertEquals(NETWORK, AssistantApiClient.ApiEvent.Error("Connection lost — unable to reconnect").kind)
    }
}

package app.wakelark.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

/** The setup's "Test connection": each failure gets its own line (2026-10-29). */
class HealthProbeTest {
    @Test
    fun exceptionsMapToWhatTheUserCanFix() {
        val cases = listOf(
            UnknownHostException("Unable to resolve host \"myserver.example.ts.net\"") to HealthProbe.Failure.UNKNOWN_HOST,
            ConnectException("failed to connect to /192.168.1.20 (port 8091) from /:: (port 0): connect failed: ECONNREFUSED (Connection refused)") to HealthProbe.Failure.REFUSED,
            SocketTimeoutException("failed to connect to /192.168.1.20 (port 8091) from /:: (port 0) after 5000ms") to HealthProbe.Failure.UNREACHABLE,
            NoRouteToHostException("Host unreachable") to HealthProbe.Failure.UNREACHABLE,
            SocketTimeoutException("timeout") to HealthProbe.Failure.SLOW,
            SSLHandshakeException("Unable to parse TLS packet header") to HealthProbe.Failure.TLS,
            IllegalArgumentException("Expected URL scheme 'http' or 'https'") to HealthProbe.Failure.BAD_ADDRESS,
            ConnectException("Connection reset") to HealthProbe.Failure.REFUSED,
            IllegalStateException("something else") to HealthProbe.Failure.OTHER,
        )
        for ((e, want) in cases) assertEquals(e.message, want, HealthProbe.classify(e))
    }

    @Test
    fun causeChainIsRead() {
        assertEquals(HealthProbe.Failure.UNKNOWN_HOST, HealthProbe.classify(java.io.IOException("wrapped", UnknownHostException("x"))))
    }

    @Test
    fun onlyTheVoiceServersReplyCountsAsConnected() {
        assertTrue(HealthProbe.fromHttp(200, """{"ok": true, "model": "m", "live_sessions": []}""", 40) is HealthProbe.Result.Ok)
        // A router page or another web server on that port.
        assertEquals(HealthProbe.Result.Failed(HealthProbe.Failure.NOT_VOICE_SERVER, 200), HealthProbe.fromHttp(200, "<html>Welcome</html>", 40))
        assertEquals(HealthProbe.Result.Failed(HealthProbe.Failure.NOT_VOICE_SERVER, 200), HealthProbe.fromHttp(200, """{"ok": false}""", 40))
        assertEquals(HealthProbe.Result.Failed(HealthProbe.Failure.NOT_VOICE_SERVER, 404), HealthProbe.fromHttp(404, "", 40))
        assertEquals(HealthProbe.Result.Failed(HealthProbe.Failure.AUTH, 401), HealthProbe.fromHttp(401, "", 40))
        assertEquals(HealthProbe.Result.Failed(HealthProbe.Failure.AUTH, 403), HealthProbe.fromHttp(403, "", 40))
        assertEquals(HealthProbe.Result.Failed(HealthProbe.Failure.SERVER_ERROR, 502), HealthProbe.fromHttp(502, "", 40))
    }

    @Test
    fun passWithATokenSaysOnlyThatTheServerAnswered() {
        // /health may be open on a server that checks tokens elsewhere: a pass must not claim the token was accepted.
        val line = HealthProbe.message(HealthProbe.Result.Ok(40), tokenSet = true)
        assertTrue(line.contains("the server answered"))
        assertTrue(line.contains("first request"))
        assertFalse(line.contains("is checked"))
        assertFalse(HealthProbe.message(HealthProbe.Result.Ok(40), tokenSet = false).contains("token"))
    }

    @Test
    fun everyFailureHasItsOwnLine() {
        val lines = HealthProbe.Failure.entries.map { HealthProbe.message(HealthProbe.Result.Failed(it, 500), tokenSet = false) }
        assertEquals(lines.size, lines.toSet().size)
        assertTrue(lines.none { it.contains('\u2014') })
    }

    @Test
    fun requestCarriesTheTokenOnlyWhenSet() {
        assertEquals("Bearer abc", HealthProbe.request("http://192.168.1.20:8091", "abc").header("Authorization"))
        assertEquals(null, HealthProbe.request("http://192.168.1.20:8091", "").header("Authorization"))
        assertEquals("http://192.168.1.20:8091/health", HealthProbe.request("http://192.168.1.20:8091", "").url.toString())
    }
}

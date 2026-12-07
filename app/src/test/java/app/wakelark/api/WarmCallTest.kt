package app.wakelark.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WarmCallTest {
    @Test fun oneCallPerMinute() {
        val p = WarmCall.Policy()
        assertTrue(p.allow(1_000L, true))
        assertFalse(p.allow(30_000L, true))
        assertFalse(p.allow(60_999L, true))
        assertTrue(p.allow(61_000L, true))
    }

    @Test fun noServerNoCallAndNothingRecorded() {
        val p = WarmCall.Policy()
        assertFalse(p.allow(1_000L, false))
        assertTrue(p.allow(1_001L, true))
    }

    @Test fun aClockStepBackDoesNotLockItOutForever() {
        val p = WarmCall.Policy()
        assertTrue(p.allow(100_000L, true))
        assertTrue(p.allow(10L, true))
    }

    @Test fun networkRegainedOnlyOnTheWayUp() {
        assertTrue(WarmCall.networkRegained(false, true))
        assertFalse(WarmCall.networkRegained(true, true))
        assertFalse(WarmCall.networkRegained(true, false))
        assertFalse(WarmCall.networkRegained(false, false))
    }

    @Test fun requestCarriesTheTokenAndTheSessionId() {
        val r = WarmCall.request("http://example.com:8091/", "tok", "abc")
        assertEquals("http://example.com:8091/v1/warm", r.url.toString())
        assertEquals("POST", r.method)
        assertEquals("Bearer tok", r.header("Authorization"))
        val buf = okio.Buffer().also { r.body!!.writeTo(it) }
        assertEquals("{\"previous_response_id\":\"abc\"}", buf.readUtf8())
    }

    @Test fun requestWithoutHistoryOrTokenIsEmptyAndOpen() {
        val r = WarmCall.request("http://example.com:8091", "", null)
        assertEquals(null, r.header("Authorization"))
        val buf = okio.Buffer().also { r.body!!.writeTo(it) }
        assertEquals("{}", buf.readUtf8())
    }

    @Test fun stateWordIsRead() {
        assertEquals("spare", WarmCall.stateOf("{\"ok\": true, \"state\": \"spare\"}"))
        assertEquals("recent", WarmCall.stateOf("{\"state\":\"recent\",\"ok\":true}"))
        assertEquals("unknown", WarmCall.stateOf("{\"ok\": true}"))
        assertEquals("unknown", WarmCall.stateOf(""))
    }

    @Test fun timingLines() {
        assertEquals("First turn after start: first reply text after 7400ms (no warm call)", WarmCall.Timing.line(true, 7400, null, null))
        assertEquals("First turn after start: first reply text after 1900ms (warm call started 45s earlier)", WarmCall.Timing.line(true, 1900, "started", 45_000))
        assertEquals("Turn: first reply text after 2400ms (warm call recent)", WarmCall.Timing.line(false, 2400, "recent", null))
    }

    @Test fun wakePhraseIsAReasonAndLogsItsLabel() {
        assertEquals("wake phrase heard", WarmCall.Reason.WAKE.label)
        // The wake warm-up goes through the same once-a-minute gate as every other reason.
        val p = WarmCall.Policy()
        assertTrue(p.allow(0L, true))
        assertFalse(p.allow(10_000L, true))
    }
}

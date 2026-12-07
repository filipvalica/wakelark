package app.wakelark.service

import app.wakelark.api.ApiErrorKind
import org.junit.Assert.*
import org.junit.Test

class OfflineTurnTest {
    @Test fun networkIsHeldButServerErrorsAreNot() {
        assertTrue(OfflineTurn.holds(ApiErrorKind.NETWORK, false))
        assertFalse(OfflineTurn.holds(ApiErrorKind.SERVER, true))
        assertFalse(OfflineTurn.holds(ApiErrorKind.AUTH, true))
        assertFalse(OfflineTurn.holds(ApiErrorKind.CANCELLED, true))
    }

    @Test fun timeoutIsHeldOnlyWhenTheHealthPingFailsToo() {
        assertTrue(OfflineTurn.holds(ApiErrorKind.TIMEOUT, true))
        assertFalse(OfflineTurn.holds(ApiErrorKind.TIMEOUT, false))
    }

    @Test fun expiresAtTenMinutes() {
        assertFalse(OfflineTurn.expired(1_000L, 1_000L + OfflineTurn.EXPIRY_MS - 1))
        assertTrue(OfflineTurn.expired(1_000L, 1_000L + OfflineTurn.EXPIRY_MS))
    }

    @Test fun mergeKeepsFirstTimeAndJoinsWords() {
        val a = OfflineTurn.Held("what time is it", "a", 100L)
        val b = OfflineTurn.Held("and the weather", "b", 200L)
        val m = OfflineTurn.merge(a, b)
        assertEquals("what time is it and the weather", m.text)
        assertEquals("b", m.id)
        assertEquals(100L, m.atMs)
        assertSame(b, OfflineTurn.merge(null, b))
    }

    @Test fun resendNeedsHealthyLinkAndIdle() {
        assertTrue(OfflineTurn.mayResend(true, false))
        assertFalse(OfflineTurn.mayResend(false, false))
        assertFalse(OfflineTurn.mayResend(true, true))
    }
}

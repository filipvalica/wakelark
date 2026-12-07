package app.wakelark.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

class RouteSettleTest {
    @Before fun clean() = RouteSettle.resetForTest()

    @Test fun nothingChangesWithoutARouteChange() {
        assertFalse(RouteSettle.active(1_000L))
        assertEquals(0L, RouteSettle.graceBonusMs(1_000L))
        assertEquals(0L, RouteSettle.joinWaitMs(0L, blank = false, nowMs = 1_000L))
    }

    @Test fun afterARouteChangeTheEndOfSpeechWaitsLonger() {
        RouteSettle.mark(10_000L)
        assertEquals(RouteSettle.EXTRA_GRACE_MS, RouteSettle.graceBonusMs(10_000L))
        assertEquals(RouteSettle.EXTRA_GRACE_MS, RouteSettle.graceBonusMs(10_000L + RouteSettle.SETTLE_MS))
        assertEquals(0L, RouteSettle.graceBonusMs(10_000L + RouteSettle.SETTLE_MS + 1))
    }

    @Test fun aFinishedLookingResultWaitsAboutASecondForSpeechToResume() {
        RouteSettle.mark(0L)
        assertEquals(RouteSettle.RESUME_JOIN_MS, RouteSettle.joinWaitMs(0L, blank = false, nowMs = 5_000L))
        assertEquals(1_000L, RouteSettle.RESUME_JOIN_MS)
    }

    @Test fun anExistingWaitIsKeptAndABlankNeverWaits() {
        RouteSettle.mark(0L)
        assertEquals(2_500L, RouteSettle.joinWaitMs(2_500L, blank = false, nowMs = 5_000L))
        assertEquals(0L, RouteSettle.joinWaitMs(0L, blank = true, nowMs = 5_000L))
    }

    @Test fun afterTheSettleTimeTurnsAreAsBefore() {
        RouteSettle.mark(0L)
        assertEquals(0L, RouteSettle.joinWaitMs(0L, blank = false, nowMs = RouteSettle.SETTLE_MS + 1))
    }

    @Test fun aClockThatRunsBackwardsDoesNotKeepItOn() {
        RouteSettle.mark(50_000L)
        assertFalse(RouteSettle.active(10_000L))
    }
}

package app.wakelark.screenshot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenWakePlanTest {
    @Test fun screenOnAndUnlockedCapturesAtOnce() =
        assertEquals(ScreenWakePlan.Plan.CaptureNow, ScreenWakePlan.decide(interactive = true, keyguardLocked = false))

    @Test fun screenOffAndNotLockedWakesWaitsForTheFirstFrameThenCaptures() =
        assertEquals(ScreenWakePlan.Plan.WakeThenCapture(ScreenWakePlan.FIRST_FRAME_WAIT_MS), ScreenWakePlan.decide(interactive = false, keyguardLocked = false))

    @Test fun lockedSaysSoAndNeverCaptures() {
        val on = ScreenWakePlan.decide(interactive = true, keyguardLocked = true)
        val off = ScreenWakePlan.decide(interactive = false, keyguardLocked = true)
        assertEquals(ScreenWakePlan.Plan.Locked(wake = false, line = ScreenWakePlan.LOCKED_LINE), on)
        // With the screen off the screen is also turned on so the lock screen can be unlocked.
        assertEquals(ScreenWakePlan.Plan.Locked(wake = true, line = ScreenWakePlan.LOCKED_LINE), off)
    }

    @Test fun theLockedLineIsPlain() {
        val l = ScreenWakePlan.LOCKED_LINE
        assertTrue(l.contains("locked"))
        assertFalse(l.contains('—'))
        assertTrue(l.endsWith("."))
    }

    @Test fun theWaitIsUnderASecondAndTheHoldIsBounded() {
        assertTrue(ScreenWakePlan.FIRST_FRAME_WAIT_MS in 500..1_500)
        assertTrue(ScreenWakePlan.HOLD_MS >= ScreenAccess.CAPTURE_TIMEOUT_MS)
    }

    @Test fun anAllBlackFrameIsRefusedAndAnyContentIsKept() {
        assertTrue(ScreenWakePlan.allBlack(IntArray(256) { 0xFF000000.toInt() }))
        assertTrue(ScreenWakePlan.allBlack(IntArray(256) { 0xFF020202.toInt() }))
        assertFalse(ScreenWakePlan.allBlack(IntArray(256) { if (it == 100) 0xFF404040.toInt() else 0xFF000000.toInt() }))
        assertFalse(ScreenWakePlan.allBlack(IntArray(256) { 0xFFFFFFFF.toInt() }))
        assertFalse(ScreenWakePlan.allBlack(IntArray(0)))
        assertTrue(ScreenWakePlan.BLACK_LINE.endsWith("."))
    }
}

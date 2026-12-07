package app.wakelark.service

import app.wakelark.service.ScreenHoldPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenHoldPolicyTest {
    @Test fun theScreenIsHeldOnlyWhenArmedChargingAndTheDeviceIsConnected() {
        for (armed in listOf(true, false)) for (charging in listOf(true, false)) for (device in listOf(true, false)) {
            assertEquals("armed=$armed charging=$charging device=$device", armed && charging && device, ScreenHoldPolicy.shouldHold(armed, charging, device))
        }
    }

    @Test fun theLockIsTakenOnceAndDroppedOnce() {
        assertEquals(Action.ACQUIRE, ScreenHoldPolicy.action(want = true, held = false))
        assertEquals(Action.NONE, ScreenHoldPolicy.action(want = true, held = true))
        assertEquals(Action.RELEASE, ScreenHoldPolicy.action(want = false, held = true))
        assertEquals(Action.NONE, ScreenHoldPolicy.action(want = false, held = false))
    }

    @Test fun theLogNamesTheFirstMissingCondition() {
        assertEquals("not armed", ScreenHoldPolicy.why(false, false, false))
        assertEquals("not charging", ScreenHoldPolicy.why(true, false, true))
        assertEquals("no connected device has the switch on", ScreenHoldPolicy.why(true, true, false))
    }
}

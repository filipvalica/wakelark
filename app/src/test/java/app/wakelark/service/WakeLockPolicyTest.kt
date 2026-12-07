package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeLockPolicyTest {
    @Test fun armedOnBatteryRenews() = assertEquals(WakeLockPolicy.Action.RENEW, WakeLockPolicy.onTick(armed = true, charging = false, held = true))
    @Test fun armedOnBatteryRenewsEvenIfTheLockAlreadyLapsed() = assertEquals(WakeLockPolicy.Action.RENEW, WakeLockPolicy.onTick(armed = true, charging = false, held = false))
    @Test fun chargingReleasesAHeldLock() = assertEquals(WakeLockPolicy.Action.RELEASE, WakeLockPolicy.onTick(armed = true, charging = true, held = true))
    @Test fun chargingWithNoLockDoesNothing() = assertEquals(WakeLockPolicy.Action.NONE, WakeLockPolicy.onTick(armed = true, charging = true, held = false))
    @Test fun notArmedDoesNothing() = assertEquals(WakeLockPolicy.Action.NONE, WakeLockPolicy.onTick(armed = false, charging = false, held = true))

    @Test fun theLeaseIsShorterThanTheOldTenHourCapAndRenewedWellBeforeItEnds() {
        assertTrue(WakeLockPolicy.LEASE_MS < 10 * 60 * 60 * 1000L)
        assertTrue(WakeLockPolicy.RENEW_MS * 2 <= WakeLockPolicy.LEASE_MS)
    }

    @Test fun everyDecisionIsLogged() {
        assertTrue(WakeLockPolicy.logLine(WakeLockPolicy.Action.RENEW, false).contains("renewed"))
        assertTrue(WakeLockPolicy.logLine(WakeLockPolicy.Action.RELEASE, true).contains("charger"))
        assertTrue(WakeLockPolicy.logLine(WakeLockPolicy.Action.NONE, true).contains("charging"))
    }
}

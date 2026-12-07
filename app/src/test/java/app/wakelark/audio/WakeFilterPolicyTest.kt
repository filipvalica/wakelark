package app.wakelark.audio

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeFilterPolicyTest {
    @Test
    fun autoFollowsTheRoute() {
        assertTrue(WakeFilterPolicy.resolve(WakeFilterMode.AUTO, AudioRoute.HANDS_FREE_OR_CAR))
        assertFalse(WakeFilterPolicy.resolve(WakeFilterMode.AUTO, AudioRoute.PHONE))
        assertFalse(WakeFilterPolicy.resolve(WakeFilterMode.AUTO, AudioRoute.WIRED))
    }

    @Test
    fun overridesIgnoreTheRoute() {
        for (r in AudioRoute.entries) {
            assertTrue(WakeFilterPolicy.resolve(WakeFilterMode.ON, r))
            assertFalse(WakeFilterPolicy.resolve(WakeFilterMode.OFF, r))
        }
    }

    @Test
    fun routeClassification() {
        assertEquals(AudioRoute.HANDS_FREE_OR_CAR, WakeFilterPolicy.routeOf(carMode = true, handsFreeDevice = false, wiredDevice = false))
        assertEquals(AudioRoute.HANDS_FREE_OR_CAR, WakeFilterPolicy.routeOf(false, true, true))
        assertEquals(AudioRoute.WIRED, WakeFilterPolicy.routeOf(false, false, true))
        assertEquals(AudioRoute.PHONE, WakeFilterPolicy.routeOf(false, false, false))
    }

    @Test
    fun bluetoothOutputsCountSoTheRouteDoesNotDependOnTheAppsOwnCallLink() {
        assertTrue(WakeFilterPolicy.handsFreeType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertTrue(WakeFilterPolicy.handsFreeType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertTrue(WakeFilterPolicy.handsFreeType(AudioDeviceInfo.TYPE_BLE_HEADSET))
        assertFalse(WakeFilterPolicy.handsFreeType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertFalse(WakeFilterPolicy.handsFreeType(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        // Earbuds connected, with and without the call link open: the same answer.
        val withLink = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        val withoutLink = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        assertEquals(withLink.any { WakeFilterPolicy.handsFreeType(it) }, withoutLink.any { WakeFilterPolicy.handsFreeType(it) })
    }

    @Test
    fun modeIsDerivedFromTheOldSwitchOnlyWhenNothingNewIsSaved() {
        assertEquals(WakeFilterMode.AUTO, WakeFilterMode.derive(null, legacyPresent = false, legacyValue = false))
        assertEquals(WakeFilterMode.ON, WakeFilterMode.derive(null, true, true))
        assertEquals(WakeFilterMode.OFF, WakeFilterMode.derive(null, true, false))
        assertEquals(WakeFilterMode.AUTO, WakeFilterMode.derive("auto", true, true))
        assertEquals(WakeFilterMode.OFF, WakeFilterMode.derive("off", false, false))
        assertEquals(WakeFilterMode.AUTO, WakeFilterMode.derive("garbage", false, false))
    }

    @Test
    fun noiseAddsTheFilterOnlyInAuto() {
        assertTrue(WakeFilterPolicy.noiseMayAdd(WakeFilterMode.AUTO))
        assertFalse(WakeFilterPolicy.noiseMayAdd(WakeFilterMode.OFF))
        assertFalse(WakeFilterPolicy.noiseMayAdd(WakeFilterMode.ON))
    }

    @Test
    fun logLineSaysWhy() {
        assertEquals("Road-noise filter on (auto, route hands_free_or_car)", WakeFilterPolicy.logLine(WakeFilterMode.AUTO, AudioRoute.HANDS_FREE_OR_CAR, true))
    }
}

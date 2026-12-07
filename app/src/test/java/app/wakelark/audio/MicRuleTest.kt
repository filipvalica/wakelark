package app.wakelark.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MicRuleTest {
    private val day = 1_700_000_000_000L
    private fun d(o: MicOverride, connected: Boolean, cal: Mic? = null) = MicRule.decide(o, connected, cal, if (cal != null) day else null)

    @Test fun autoUsesTheDeviceMicWhileConnected() = assertEquals(MicDecision(Mic.DEVICE, MicWhy.DEFAULT), d(MicOverride.AUTO, true))
    @Test fun autoUsesThePhoneMicWhenNothingIsConnected() = assertEquals(MicDecision(Mic.PHONE, MicWhy.DEFAULT), d(MicOverride.AUTO, false))
    @Test fun aCalibrationThatPickedThePhoneMovesAuto() = assertEquals(MicDecision(Mic.PHONE, MicWhy.CALIBRATED, day), d(MicOverride.AUTO, true, Mic.PHONE))
    @Test fun aCalibrationThatKeptTheDeviceIsShownAsCalibrated() = assertEquals(MicDecision(Mic.DEVICE, MicWhy.CALIBRATED, day), d(MicOverride.AUTO, true, Mic.DEVICE))
    @Test fun phoneOverrideWinsEverywhere() {
        assertEquals(MicDecision(Mic.PHONE, MicWhy.SET_BY_YOU), d(MicOverride.PHONE, true))
        assertEquals(MicDecision(Mic.PHONE, MicWhy.SET_BY_YOU), d(MicOverride.PHONE, false, Mic.DEVICE))
    }
    @Test fun deviceOverrideBeatsACalibrationThatPickedThePhone() = assertEquals(MicDecision(Mic.DEVICE, MicWhy.SET_BY_YOU), d(MicOverride.DEVICE, true, Mic.PHONE))
    @Test fun deviceOverrideWithNothingConnectedFallsBackToThePhone() = assertEquals(MicDecision(Mic.PHONE, MicWhy.DEFAULT), d(MicOverride.DEVICE, false))

    @Test fun theWordsOnTheRow() {
        val fmt = { _: Long -> "5 Nov" }
        assertEquals("Device mic", d(MicOverride.AUTO, true).micLabel)
        assertEquals("Phone mic", d(MicOverride.PHONE, true).micLabel)
        assertEquals("default", d(MicOverride.AUTO, true).whyText(fmt))
        assertEquals("calibrated 5 Nov", d(MicOverride.AUTO, true, Mic.DEVICE).whyText(fmt))
        assertEquals("set by you", d(MicOverride.PHONE, true).whyText(fmt))
    }

    @Test fun overrideParsing() {
        assertEquals(MicOverride.AUTO, MicOverride.of(null))
        assertEquals(MicOverride.PHONE, MicOverride.of("phone"))
        assertEquals(MicOverride.DEVICE, MicOverride.of("DEVICE"))
        assertEquals(MicOverride.AUTO, MicOverride.of("nonsense"))
        assertNull(MicOverride.entries.firstOrNull { it.stored == "nonsense" })
    }
}

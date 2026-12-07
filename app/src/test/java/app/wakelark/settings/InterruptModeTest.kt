package app.wakelark.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InterruptModeTest {
    @Test
    fun keyAndValuesAreWhatTheServiceReads() {
        assertEquals("interrupt_mode", InterruptMode.KEY)
        assertEquals(listOf("auto", "talk", "wake", "off"), InterruptMode.entries.map { it.stored })
    }

    @Test
    fun theTwoOldSwitchesStillGetWritten() {
        assertEquals(true to true, InterruptMode.AUTO.bargeIn to InterruptMode.AUTO.talkOver)
        assertEquals(true to true, InterruptMode.TALK.bargeIn to InterruptMode.TALK.talkOver)
        assertEquals(true to false, InterruptMode.WAKE.bargeIn to InterruptMode.WAKE.talkOver)
        assertEquals(false to false, InterruptMode.OFF.bargeIn to InterruptMode.OFF.talkOver)
    }

    @Test
    fun withoutTheKeyTheModeComesFromTheSwitches() {
        assertEquals(InterruptMode.OFF, InterruptMode.derive(null, bargeIn = false, talkOver = true))
        assertEquals(InterruptMode.OFF, InterruptMode.derive(null, bargeIn = false, talkOver = false))
        assertEquals(InterruptMode.AUTO, InterruptMode.derive(null, bargeIn = true, talkOver = true))
        assertEquals(InterruptMode.WAKE, InterruptMode.derive(null, bargeIn = true, talkOver = false))
    }

    @Test
    fun aSavedModeIsKeptWhileTheSwitchesAgreeWithIt() {
        assertEquals(InterruptMode.TALK, InterruptMode.derive("talk", true, true))
        assertEquals(InterruptMode.AUTO, InterruptMode.derive("auto", true, true))
        assertEquals(InterruptMode.WAKE, InterruptMode.derive("wake", true, false))
        assertEquals(InterruptMode.OFF, InterruptMode.derive("off", false, false))
        assertEquals(InterruptMode.OFF, InterruptMode.derive("off", false, true))
    }

    @Test
    fun switchesChangedBehindTheKeysBackWin() {
        // An older build turned talk-over off and left interrupt_mode=auto behind.
        assertEquals(InterruptMode.WAKE, InterruptMode.derive("auto", true, false))
        assertEquals(InterruptMode.OFF, InterruptMode.derive("talk", false, false))
        assertEquals(InterruptMode.AUTO, InterruptMode.derive("wake", true, true))
    }

    @Test
    fun everyModeRoundTripsThroughItsOwnFlags() {
        for (m in InterruptMode.entries) assertEquals(m, InterruptMode.derive(m.stored, m.bargeIn, m.talkOver))
        assertEquals(null, InterruptMode.fromStored("both"))
    }

    @Test
    fun theChoiceNeedsTheOnDeviceListener() {
        assertTrue(InterruptMode.enabled(wakeOnDevice = true))
        assertFalse(InterruptMode.enabled(wakeOnDevice = false))
    }
}

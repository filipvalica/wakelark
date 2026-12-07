package app.wakelark.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeMicChoiceTest {
    private val phoneAndBuds = listOf(15, 7)

    @Test fun deviceMicChosenWhenOneIsConnected() =
        assertEquals(WakeMicChoice.Plan.PIN_DEVICE, WakeMicChoice.plan(phoneAndBuds, Mic.DEVICE))

    @Test fun phoneMicChosenIsPinned() =
        assertEquals(WakeMicChoice.Plan.PIN_BUILTIN, WakeMicChoice.plan(phoneAndBuds, Mic.PHONE))

    @Test fun theSameChoiceHoldsWhateverTheConversationIsDoing() {
        // v52 kept the headset mic for talk-over and pinned the phone mic otherwise; there is no such exception now:
        // the plan has no argument for it, so a reply that arms talk-over gets the device's rule like any other arm.
        assertEquals(WakeMicChoice.Plan.PIN_DEVICE, WakeMicChoice.plan(phoneAndBuds, Mic.DEVICE))
        assertEquals(WakeMicChoice.Plan.PIN_DEVICE, WakeMicChoice.plan(listOf(15, 7, 26), Mic.DEVICE))
    }

    @Test fun wiredAndBleHeadsetsAreDeviceMicsToo() {
        assertEquals(WakeMicChoice.Plan.PIN_DEVICE, WakeMicChoice.plan(listOf(15, 26), Mic.DEVICE))
        assertEquals(WakeMicChoice.Plan.PIN_DEVICE, WakeMicChoice.plan(listOf(15, 3), Mic.DEVICE))
        assertEquals(WakeMicChoice.Plan.PIN_DEVICE, WakeMicChoice.plan(listOf(15, 22), Mic.DEVICE))
    }

    @Test fun nothingConnectedLeavesTheDefaultForADeviceChoice() =
        assertEquals(WakeMicChoice.Plan.LEAVE_DEFAULT, WakeMicChoice.plan(listOf(15), Mic.DEVICE))

    @Test fun noBuiltInMicListedLeavesTheDefault() =
        assertEquals(WakeMicChoice.Plan.LEAVE_DEFAULT, WakeMicChoice.plan(listOf(7), Mic.PHONE))

    @Test fun emptyListLeavesTheDefault() {
        assertEquals(WakeMicChoice.Plan.LEAVE_DEFAULT, WakeMicChoice.plan(emptyList(), Mic.PHONE))
        assertEquals(WakeMicChoice.Plan.LEAVE_DEFAULT, WakeMicChoice.plan(emptyList(), Mic.DEVICE))
    }

    @Test fun repinTable() {
        val b = WakeMicChoice.Plan.PIN_BUILTIN
        val d = WakeMicChoice.Plan.PIN_DEVICE
        assertTrue(WakeMicChoice.needsRepin(7, b, 0))
        assertTrue(WakeMicChoice.needsRepin(7, b, 2))
        assertFalse("after the limit the listener stops asking", WakeMicChoice.needsRepin(7, b, WakeMicChoice.MAX_REPINS))
        assertFalse(WakeMicChoice.needsRepin(15, b))
        assertFalse(WakeMicChoice.needsRepin(null, b))
        assertTrue("any non-phone route counts", WakeMicChoice.needsRepin(26, b))
        // The device mic was asked for and the recorder sits on the phone mic.
        assertTrue(WakeMicChoice.needsRepin(15, d))
        assertFalse(WakeMicChoice.needsRepin(7, d))
        assertFalse(WakeMicChoice.needsRepin(26, d))
        assertFalse(WakeMicChoice.needsRepin(15, d, WakeMicChoice.MAX_REPINS))
        assertFalse("nothing was asked for", WakeMicChoice.needsRepin(7, WakeMicChoice.Plan.LEAVE_DEFAULT))
    }

    @Test fun outcomeReadsTheRoutedDevice() {
        assertEquals(WakeMicChoice.Outcome.PINNED, WakeMicChoice.outcome(WakeMicChoice.Plan.PIN_BUILTIN, 15))
        assertEquals(WakeMicChoice.Outcome.KEPT_HEADSET, WakeMicChoice.outcome(WakeMicChoice.Plan.PIN_BUILTIN, 7))
        assertEquals(WakeMicChoice.Outcome.KEPT_HEADSET, WakeMicChoice.outcome(WakeMicChoice.Plan.PIN_BUILTIN, null))
        assertEquals(WakeMicChoice.Outcome.PINNED, WakeMicChoice.outcome(WakeMicChoice.Plan.PIN_DEVICE, 7))
        assertEquals(WakeMicChoice.Outcome.KEPT_PHONE, WakeMicChoice.outcome(WakeMicChoice.Plan.PIN_DEVICE, 15))
        assertEquals(WakeMicChoice.Outcome.NOT_ASKED, WakeMicChoice.outcome(WakeMicChoice.Plan.LEAVE_DEFAULT, 7))
    }

    @Test fun armLineNamesPlanOutcomeAndHeldState() {
        val line = WakeMicChoice.armLine(WakeMicChoice.Plan.PIN_BUILTIN, WakeMicChoice.Outcome.KEPT_HEADSET, true, true, "7:Car")
        assertEquals("Wake mic arm: plan=pin_builtin held=true preferred=true routed=7:Car -> kept_headset", line)
        assertTrue(WakeMicChoice.armLine(WakeMicChoice.Plan.LEAVE_DEFAULT, WakeMicChoice.Outcome.NOT_ASKED, null, false, "15:Phone").contains("preferred=n/a"))
        // The final mic and why it was chosen are on the line, so the log and the header badge agree.
        assertTrue(WakeMicChoice.armLine(WakeMicChoice.Plan.PIN_DEVICE, WakeMicChoice.Outcome.PINNED, true, false, "7:Car", "Device mic, default").endsWith("-> pinned (Device mic, default)"))
    }
}

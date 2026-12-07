package app.wakelark.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LinkHoldTest {
    @Test fun theLinkIsKeptWhileArmed() = assertEquals(LinkHold.IDLE, LinkHold.lingerMs(voiceMode = true, musicActive = false, inCall = false, holding = true))
    @Test fun idleTakesTheLinkWhenNothingElseNeedsAudio() = assertTrue(LinkHold.takeForIdle(voiceMode = true, musicActive = false, inCall = false, holding = false, conversation = false))
    @Test fun idleDoesNotTakeTheLinkOverMusic() = assertFalse(LinkHold.takeForIdle(true, musicActive = true, inCall = false, holding = false, conversation = false))
    @Test fun idleDoesNotTakeTheLinkDuringACallOrConversation() { assertFalse(LinkHold.takeForIdle(true, false, inCall = true, holding = false, conversation = false)); assertFalse(LinkHold.takeForIdle(true, false, false, holding = false, conversation = true)) }
    @Test fun idleDoesNotTakeAgainWhenHeld() = assertFalse(LinkHold.takeForIdle(true, false, false, holding = true, conversation = false))
    @Test fun musicDropsAnIdleHold() = assertTrue(LinkHold.dropIdle(lingering = true, musicActive = true, inCall = false, voiceMode = true))
    @Test fun aCallOrVoiceOffDropsAnIdleHold() { assertTrue(LinkHold.dropIdle(true, false, inCall = true, voiceMode = true)); assertTrue(LinkHold.dropIdle(true, false, false, voiceMode = false)) }
    @Test fun quietIdleHoldIsKept() = assertFalse(LinkHold.dropIdle(lingering = true, musicActive = false, inCall = false, voiceMode = true))
    @Test fun aQuickDropRefusesIdleHolds() { assertTrue(LinkHold.refusedIdle(1_300L)); assertFalse(LinkHold.refusedIdle(LinkHold.QUICK_DROP_MS)); assertFalse(LinkHold.refusedIdle(600_000L)) }
    @Test fun aRefusingDeviceIsNotTakenWhileIdle() = assertFalse(LinkHold.takeForIdle(true, false, false, holding = false, conversation = false, refused = true))
    @Test fun noHoldNothingToDrop() = assertFalse(LinkHold.dropIdle(lingering = false, musicActive = true, inCall = false, voiceMode = true))
    @Test fun notKeptWhenNothingIsHeld() = assertEquals(0L, LinkHold.lingerMs(true, false, false, holding = false))
    @Test fun notKeptOverMusic() = assertEquals(0L, LinkHold.lingerMs(true, musicActive = true, inCall = false, holding = true))
    @Test fun notKeptDuringACall() = assertEquals(0L, LinkHold.lingerMs(true, false, inCall = true, holding = true))
    @Test fun notKeptWithVoiceModeOff() = assertEquals(0L, LinkHold.lingerMs(voiceMode = false, musicActive = false, inCall = false, holding = true))
    @Test fun theHoldIsAMinute() = assertEquals(60_000L, LinkHold.LINGER_MS)

    @Test fun theLogLinesSayWhat() {
        assertTrue(LinkHold.logLine(60_000L).contains("60 s"))
        assertEquals("releasing the Bluetooth voice link now", LinkHold.logLine(0L))
    }

    // -- the wake recorder does not open on a link that is not up --

    private val sco = WakeMicChoice.TYPE_BLUETOOTH_SCO

    @Test fun deviceMicOverScoWaitsForTheLink() =
        assertEquals(WakeOpenRoute.First.PHONE_THEN_MOVE, WakeOpenRoute.first(planDevice = true, targetType = sco, linkUp = false, phoneMicOffered = true))
    @Test fun withTheLinkUpItOpensOnTheDeviceMic() =
        assertEquals(WakeOpenRoute.First.AS_PLANNED, WakeOpenRoute.first(true, sco, linkUp = true, phoneMicOffered = true))
    @Test fun otherDeviceMicsNeedNoLink() {
        assertEquals(WakeOpenRoute.First.AS_PLANNED, WakeOpenRoute.first(true, WakeMicChoice.TYPE_BLE_HEADSET, false, true))
        assertEquals(WakeOpenRoute.First.AS_PLANNED, WakeOpenRoute.first(true, WakeMicChoice.TYPE_USB_HEADSET, false, true))
        assertEquals(WakeOpenRoute.First.AS_PLANNED, WakeOpenRoute.first(true, WakeMicChoice.TYPE_WIRED_HEADSET, false, true))
    }
    @Test fun aPhoneMicPlanIsLeftAlone() = assertEquals(WakeOpenRoute.First.AS_PLANNED, WakeOpenRoute.first(false, WakeMicChoice.TYPE_BUILTIN_MIC, false, true))
    @Test fun withoutAPhoneMicToStartOnItGoesAsPlanned() = assertEquals(WakeOpenRoute.First.AS_PLANNED, WakeOpenRoute.first(true, sco, false, phoneMicOffered = false))

    @Test fun theLinkIsUpWhenReportedOrHeld() {
        try {
            ScoLink.connected = false
            assertFalse(ScoLink.up(false))
            assertTrue(ScoLink.up(true))
            ScoLink.connected = true
            assertTrue(ScoLink.up(false))
        } finally {
            ScoLink.connected = false
        }
    }

    @Test fun aHoldWithNoHeadsetMicLeftIsStale() {
        assertTrue(LinkHold.stale(holding = true, headsetMicPresent = false))
        assertFalse(LinkHold.stale(holding = true, headsetMicPresent = true))
        assertFalse(LinkHold.stale(holding = false, headsetMicPresent = false))
        assertFalse(LinkHold.stale(holding = false, headsetMicPresent = true))
    }
}

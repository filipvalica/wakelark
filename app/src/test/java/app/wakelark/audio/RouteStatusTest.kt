package app.wakelark.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteStatusTest {
    @Test fun justTheLabelWhenNothingIsKnown() = assertEquals("Phone", RouteStatus.line(RouteStatus.State("Phone")))

    @Test fun theLiveMicFollowsTheLabel() {
        assertEquals("Example Buds · Device mic", RouteStatus.line(RouteStatus.State("Example Buds", Mic.DEVICE)))
        assertEquals("Car · Phone mic", RouteStatus.line(RouteStatus.State("Car", Mic.PHONE)))
    }

    @Test fun noisyAndTalkOverPausedAndCallsAreNamed() {
        val s = RouteStatus.State("Car", Mic.DEVICE, noisy = true, talkOverPaused = "noise")
        assertEquals("Car · Device mic · Noisy · Talk-over paused: noise", RouteStatus.line(s))
        assertEquals("Car · In a call (Meet)", RouteStatus.line(RouteStatus.State("Car", inCall = true, callApp = "Meet")))
        assertEquals("Car · In a call (other app)", RouteStatus.line(RouteStatus.State("Car", inCall = true)))
        assertEquals("Car · In a call (other app)", RouteStatus.line(RouteStatus.State("Car", inCall = true, callApp = " ")))
    }

    @Test fun theDescriptionReadsAsSpeech() {
        val d = RouteStatus.description(RouteStatus.State("Car", Mic.DEVICE, noisy = true))
        assertEquals("Car, Device mic, Noisy", d)
        assertFalse(d.contains('·'))
    }

    @Test fun noEmDashesAnywhere() {
        val all = RouteStatus.line(RouteStatus.State("Car", Mic.PHONE, true, true, "Meet", "noise"))
        assertTrue(all.none { it == '—' })
    }
}

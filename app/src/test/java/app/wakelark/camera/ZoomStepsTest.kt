package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ZoomStepsTest {
    private fun next(c: CameraModeCommand, cur: Float) = ZoomSteps.next(c, cur, 0.6f, 10f)

    @Test
    fun stepsAreLinearAndClamped() {
        assertEquals(2f, next(CameraModeCommand.ZOOM_IN, 1f)!!, 0f)
        assertEquals(3f, next(CameraModeCommand.ZOOM_IN_MORE, 1f)!!, 0f)
        assertEquals(10f, next(CameraModeCommand.ZOOM_IN, 9.5f)!!, 0f)
        assertEquals(10f, next(CameraModeCommand.ZOOM_MAX, 1f)!!, 0f)
        assertEquals(1f, next(CameraModeCommand.ZOOM_RESET, 6f)!!, 0f)
        assertNull(next(CameraModeCommand.LOOK, 1f))
    }

    @Test
    fun resetRespectsARangeThatStartsAboveOne() {
        assertEquals(1.2f, ZoomSteps.next(CameraModeCommand.ZOOM_RESET, 3f, 1.2f, 8f)!!, 0f)
    }

    @Test
    fun aMissingAnswerIsAShortRefusalAndHasAWatchdog() {
        assertEquals("I can't zoom right now.", ZoomSteps.reply(CameraModeCommand.ZOOM_IN, null))
        assertEquals("Zoomed to 3 times.", ZoomSteps.reply(CameraModeCommand.ZOOM_IN, CameraMode.ZoomChange(2f, 3f, 10f)))
        assertEquals(true, ZoomSteps.WATCHDOG_MS in 1_000L..5_000L)
    }

    @Test
    fun theReportNamesTheRatioOrTheLimit() {
        assertEquals("Zoomed to 3 times.", ZoomSteps.say(CameraModeCommand.ZOOM_IN, 2f, 3f, 10f))
        assertEquals("Zoomed to 2.5 times.", ZoomSteps.say(CameraModeCommand.ZOOM_IN, 1.5f, 2.5f, 10f))
        assertEquals("Zoom reset.", ZoomSteps.say(CameraModeCommand.ZOOM_RESET, 4f, 1f, 10f))
        assertEquals("That is as far as it zooms.", ZoomSteps.say(CameraModeCommand.ZOOM_IN, 10f, 10f, 10f))
    }
}

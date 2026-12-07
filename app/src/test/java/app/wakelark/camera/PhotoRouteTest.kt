package app.wakelark.camera

import app.wakelark.camera.PhotoRoute.Use
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoRouteTest {
    @Test
    fun theCameraScreenKeepsTheCameraWhileItIsOpen() {
        assertEquals(Use.ONE_SHOT, PhotoRoute.of(cameraActive = false, cameraOpen = false, isLook = true))
        assertEquals(Use.SCREEN_LOOK, PhotoRoute.of(true, true, true))
        assertEquals(Use.SCREEN_SAVE, PhotoRoute.of(true, true, false))
        assertEquals(Use.PAUSED_SCREEN, PhotoRoute.of(cameraActive = false, cameraOpen = true, isLook = true))
        assertEquals(Use.PAUSED_SCREEN, PhotoRoute.of(false, true, false))
        assertFalse(PhotoRoute.PAUSED_LINE.contains("\u2014"))
    }

    @Test
    fun aTapOnAnAnswerGoesLive() {
        assertTrue(PhotoRoute.tapGoesLive(true))
        assertFalse(PhotoRoute.tapGoesLive(false))
    }
}

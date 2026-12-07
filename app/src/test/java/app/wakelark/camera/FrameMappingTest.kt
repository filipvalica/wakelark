package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameMappingTest {
    private fun near(e: Box, a: Box) {
        assertEquals(e.x1, a.x1, 0.01f); assertEquals(e.y1, a.y1, 0.01f)
        assertEquals(e.x2, a.x2, 0.01f); assertEquals(e.y2, a.y2, 0.01f)
    }

    @Test
    fun landscapeFrameInPortraitViewIsLetterboxed() {
        // 1024x768 frame in a 1080x2200 portrait screen: scale 1080/1024, centred vertically.
        val m = FrameMapping.fitCenter(1024, 768, 1080, 2200)
        val s = 1080f / 1024
        val top = (2200 - 768 * s) / 2
        near(Box(0f, top, 1080f, top + 768 * s), m.map(Box(0f, 0f, 1024f, 768f)))
        near(Box(212 * s, top + 140 * s, 398 * s, top + 610 * s), m.map(Box(212f, 140f, 398f, 610f)))
    }

    @Test
    fun portraitFrameInLandscapeViewIsPillarboxed() {
        // A tripod in landscape showing a portrait frame: 768x1024 in 2200x1080.
        val m = FrameMapping.fitCenter(768, 1024, 2200, 1080)
        val s = 1080f / 1024
        val left = (2200 - 768 * s) / 2
        near(Box(left, 0f, left + 768 * s, 1080f), m.map(Box(0f, 0f, 768f, 1024f)))
    }

    @Test
    fun matrixValuesMatchAndRotationKeepsBoxesOrdered() {
        // The ImageView matrix for the case above, as Matrix.getValues() returns it.
        val fit = FrameMapping.fitCenter(1024, 768, 1080, 2200)
        val fromValues = FrameMapping.fromMatrixValues(floatArrayOf(fit.a, 0f, fit.tx, 0f, fit.d, fit.ty, 0f, 0f, 1f))
        near(fit.map(Box(10f, 20f, 30f, 40f)), fromValues.map(Box(10f, 20f, 30f, 40f)))
        // 90 degrees clockwise into a 768-wide view: x' = 768 - y, y' = x.
        val rot = FrameMapping(0f, -1f, 1f, 0f, 768f, 0f)
        near(Box(768f - 40f, 10f, 768f - 20f, 30f), rot.map(Box(10f, 20f, 30f, 40f)))
    }
}

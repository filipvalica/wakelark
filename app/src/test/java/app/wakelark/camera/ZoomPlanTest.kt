package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomPlanTest {
    private val W = 1024
    private val H = 768

    @Test
    fun centredSmallBoxZoomsUpToTheCap() {
        val r = ZoomPlan.ratioFor(Box(487f, 364f, 537f, 404f), W, H, 1f, 0.6f, 10f)
        assertEquals(ZoomPlan.MAX_AUTO, r, 0.001f)
    }

    @Test
    fun ratioKeepsTheBoxInsideTheCentredView() {
        // Box right of centre: 700..800 x 340..420. Padded 685..815, so dx = 303, gain = 512/303 = 1.69.
        val r = ZoomPlan.ratioFor(Box(700f, 340f, 800f, 420f), W, H, 1f, 1f, 10f)
        assertEquals(1.6f, r, 0.001f)
    }

    @Test
    fun edgeBoxGainsNothing() {
        assertEquals(1f, ZoomPlan.ratioFor(Box(900f, 300f, 1020f, 400f), W, H, 1f, 1f, 10f), 0f)
    }

    @Test
    fun boxBiggerThanTheViewDoesNotZoom() {
        assertEquals(1f, ZoomPlan.ratioFor(Box(0f, 0f, 1024f, 768f), W, H, 1f, 1f, 10f), 0f)
    }

    @Test
    fun cameraMaximumAndCurrentZoomAreRespected() {
        assertEquals(3f, ZoomPlan.ratioFor(Box(487f, 364f, 537f, 404f), W, H, 1f, 1f, 3f), 0.001f)
        // Already at 2x: the new ratio is absolute, never lower than the current one.
        val r = ZoomPlan.ratioFor(Box(412f, 304f, 612f, 464f), W, H, 2f, 1f, 10f)
        assertTrue(r > 2f)
        assertEquals(2f, ZoomPlan.ratioFor(Box(0f, 0f, 1024f, 768f), W, H, 2f, 1f, 10f), 0f)
    }

    @Test
    fun badInputIsIgnored() {
        assertEquals(1f, ZoomPlan.ratioFor(Box(5f, 5f, 5f, 9f), W, H, 1f, 1f, 10f), 0f)
        assertEquals(1f, ZoomPlan.ratioFor(Box(5f, 5f, 50f, 90f), 0, 0, 1f, 1f, 10f), 0f)
    }

    @Test
    fun cropFollowsTheZoomAboutTheCentre() {
        // Box 462..562 x 354..414 at gain 4: it fills 400 px of 1024 around the centre, plus margin.
        val c = ZoomPlan.cropFor(Box(462f, 354f, 562f, 414f), W, H, 4f)
        assertEquals(0.246f, c.x1, 0.002f)
        assertEquals(0.754f, c.x2, 0.002f)
        assertTrue(c.y1 < c.y2)
    }

    @Test
    fun cropIsClampedAndNeverTiny() {
        val c = ZoomPlan.cropFor(Box(1000f, 740f, 1024f, 768f), W, H, 1f)
        assertTrue(c.x2 <= 1f && c.y2 <= 1f && c.x1 >= 0f && c.y1 >= 0f)
        assertTrue(c.x2 - c.x1 >= 0.11f)
    }

    @Test
    fun planFlagsWhetherTheCameraZooms() {
        assertTrue(ZoomPlan.plan(Box(487f, 364f, 537f, 404f), W, H, 1f, 1f, 10f).zoomed)
        val flat = ZoomPlan.plan(Box(900f, 300f, 1020f, 400f), W, H, 1f, 1f, 10f)
        assertFalse(flat.zoomed)
        // Padded past the right edge, so the span slides back inside instead of shrinking.
        assertEquals(1f, flat.crop.x2, 0f)
        assertEquals(1f - (120f / W) * 1.3f, flat.crop.x1, 0.001f)
    }

    @Test
    fun sensorRectTurnsTheCropBackIntoBufferCoordinates() {
        // Upright 3000 x 4000 (portrait) from a 4000 x 3000 buffer turned 90 degrees clockwise.
        val c = ZoomPlan.NormBox(0f, 0f, 0.5f, 0.25f)  // upright top-left: 1500 x 1000
        // Turning the buffer 90 deg cw sends the buffer's bottom-left to the upright top-left.
        assertEquals(ZoomPlan.IRect(0, 1500, 1000, 3000), ZoomPlan.sensorRect(c, 3000, 4000, 90))
        assertEquals(ZoomPlan.IRect(0, 0, 1500, 1000), ZoomPlan.sensorRect(c, 3000, 4000, 0))
        assertEquals(ZoomPlan.IRect(1500, 3000, 3000, 4000), ZoomPlan.sensorRect(c, 3000, 4000, 180))
        // 270: the buffer's top-right is the upright top-left.
        assertEquals(ZoomPlan.IRect(3000, 0, 4000, 1500), ZoomPlan.sensorRect(c, 3000, 4000, 270))
    }

    @Test
    fun decodeSampleKeepsTheLongSideAboveTheTarget() {
        assertEquals(1, ZoomPlan.sampleFor(1000, 800, 1280))
        assertEquals(2, ZoomPlan.sampleFor(2600, 1000, 1280))
        assertEquals(4, ZoomPlan.sampleFor(5200, 3000, 1280))
    }
}

package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of scene tracking that need no native library: the plausibility rule, the box math, the merge rule. OpenCV itself is exercised by the androidTest. */
class SceneTrackerTest {
    private val id = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
    private fun shift(tx: Double, ty: Double) = doubleArrayOf(1.0, 0.0, tx, 0.0, 1.0, ty, 0.0, 0.0, 1.0)
    private fun scale(s: Double) = doubleArrayOf(s, 0.0, 0.0, 0.0, s, 0.0, 0.0, 0.0, 1.0)
    /** A mild tilt: the right edge is nearer, so the perspective row is not zero. */
    private val tilt = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0006, 0.0, 1.0)

    @Test fun mapAndInvertRoundTrip() {
        val h = doubleArrayOf(1.1, 0.05, 12.0, -0.04, 0.95, -7.0, 0.0004, 0.0002, 1.0)
        val p = Homography.map(h, 100.0, 80.0)!!
        val back = Homography.map(Homography.invert(h)!!, p[0], p[1])!!
        assertEquals(100.0, back[0], 1e-6); assertEquals(80.0, back[1], 1e-6)
        assertNull(Homography.invert(DoubleArray(9)))
    }

    @Test fun plausibleViewsPass() {
        for (h in listOf(id, shift(30.0, -20.0), scale(1.3), scale(0.7), tilt)) assertTrue(Homography.sane(h, 320, 240, 40, 60))
    }

    @Test fun implausibleViewsAreRefused() {
        assertFalse("mirror", Homography.sane(doubleArrayOf(-1.0, 0.0, 320.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0), 320, 240, 40, 60))
        assertFalse("collapsed", Homography.sane(scale(0.3), 320, 240, 40, 60))
        assertFalse("blown up", Homography.sane(scale(2.5), 320, 240, 40, 60))
        assertFalse("behind the camera", Homography.sane(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, -0.01, 0.0, 1.0), 320, 240, 40, 60))
        assertFalse("extreme perspective", Homography.sane(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, -0.0035, 1.0), 320, 240, 40, 60))
    }

    @Test fun tooFewOrTooLoneInliersAreRefused() {
        assertFalse(Homography.sane(id, 320, 240, 9, 12))
        assertFalse(Homography.sane(id, 320, 240, 30, 100))
        assertTrue(Homography.sane(id, 320, 240, 40, 100))
    }

    @Test fun aShiftMovesABoxAndAZoomScalesIt() {
        // the tracker works at 2 px per box cell
        val t = SceneTracker.Transform(shift(20.0, 10.0), 2.0)
        val b = t.box(Box(10f, 10f, 30f, 20f))!!
        assertEquals(20f, b.x1, 1e-4f); assertEquals(15f, b.y1, 1e-4f); assertEquals(40f, b.x2, 1e-4f); assertEquals(25f, b.y2, 1e-4f)
        val z = SceneTracker.Transform(scale(1.5), 2.0).box(Box(10f, 10f, 30f, 20f))!!
        assertEquals(30f, z.width, 1e-4f); assertEquals(15f, z.height, 1e-4f)
    }

    @Test fun aTiltMakesTheRectangleAroundTheQuadShorterThanTheBox() {
        val t = SceneTracker.Transform(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.004, 1.0), 1.0)
        val b = t.box(Box(20f, 20f, 60f, 60f))!!
        assertTrue(b.height < 40f)  // the far (lower) edge is drawn closer: perspective changes the size along the tilt
        assertNotNull(t.box(Box(0f, 0f, 1f, 1f)))
    }

    @Test fun placementPrefersThePatchThenTheSceneAndDropsBoxesCarriedOffScreen() {
        val o = listOf(Box(10f, 10f, 30f, 30f), Box(50f, 50f, 70f, 70f), Box(145f, 90f, 165f, 110f))
        val patches = listOf(
            BoxTracker.Tracked(0, Box(12f, 11f, 32f, 31f), located = true, lost = false),
            BoxTracker.Tracked(1, Box(0f, 0f, 1f, 1f), located = false, lost = true))
        val shifted = SceneTracker.Transform(shift(10.0, 0.0))
        val placed = LiveBoxes.place(o, patches, shifted, 160, 120)
        assertEquals(listOf(0, 1), placed.map { it.index })  // box 2 moves to x = 155..175: a quarter of it is in view
        assertEquals(false, placed[0].fromScene); assertEquals(12f, placed[0].box.x1)
        assertEquals(true, placed[1].fromScene); assertEquals(60f, placed[1].box.x1)
        assertEquals(listOf(0), LiveBoxes.place(o, patches, null, 160, 120).map { it.index })
    }
}

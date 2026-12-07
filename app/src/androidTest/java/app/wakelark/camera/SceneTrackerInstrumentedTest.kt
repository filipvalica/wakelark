package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.util.Random

/** Runs the real OpenCV tracker on synthetic views (emulator or phone): a shift, a tilt, and getting back on the scene after losing it. */
class SceneTrackerInstrumentedTest {
    @Before fun load() = assumeTrue("OpenCV loads", SceneTracker.ready)

    private val w = 320
    private val h = 240

    /** Blurred noise with some blocks and lines, so there are corners and ORB features at every scale. */
    private fun scene(seed: Long): LumaGrid {
        val r = Random(seed)
        val px = IntArray(w * h) { 90 + r.nextInt(80) }
        repeat(60) {
            val x = r.nextInt(w - 30); val y = r.nextInt(h - 30); val bw = 6 + r.nextInt(24); val bh = 6 + r.nextInt(24); val c = r.nextInt(256)
            for (j in 0 until bh) for (i in 0 until bw) px[(y + j) * w + x + i] = c
        }
        val m = Mat(h, w, CvType.CV_8UC1); m.put(0, 0, ByteArray(w * h) { px[it].toByte() })
        Imgproc.GaussianBlur(m, m, Size(3.0, 3.0), 0.0)
        val b = ByteArray(w * h); m.get(0, 0, b); m.release()
        return LumaGrid(w, h, IntArray(w * h) { b[it].toInt() and 0xff })
    }

    /** The 3x3 homography (row-major) that takes the view's four corners to [dst]; the Mats are released. */
    private fun cornerHomography(dst: Array<Point>): DoubleArray {
        val src = MatOfPoint2f(Point(0.0, 0.0), Point(w.toDouble(), 0.0), Point(w.toDouble(), h.toDouble()), Point(0.0, h.toDouble()))
        val to = MatOfPoint2f(*dst)
        val hm = org.opencv.calib3d.Calib3d.findHomography(src, to)
        val v = DoubleArray(9); hm.get(0, 0, v)
        hm.release(); src.release(); to.release()
        return v
    }

    /** The scene as seen after the view's corners move to [dst] (homography by four points). */
    private fun warp(g: LumaGrid, dst: Array<Point>): LumaGrid {
        val hm = Mat(3, 3, CvType.CV_64F).apply { put(0, 0, *cornerHomography(dst)) }
        val m = Mat(h, w, CvType.CV_8UC1); m.put(0, 0, ByteArray(w * h) { g.v[it].toByte() })
        val out = Mat()
        Imgproc.warpPerspective(m, out, hm, Size(w.toDouble(), h.toDouble()), Imgproc.INTER_LINEAR, org.opencv.core.Core.BORDER_CONSTANT, org.opencv.core.Scalar(128.0))
        val b = ByteArray(w * h); out.get(0, 0, b)
        m.release(); out.release(); hm.release()
        return LumaGrid(w, h, IntArray(w * h) { b[it].toInt() and 0xff })
    }

    private fun p(x: Double, y: Double) = Point(x, y)
    private val shifted = arrayOf(p(12.0, 8.0), p(332.0, 8.0), p(332.0, 248.0), p(12.0, 248.0))
    /** A tilt: the right edge is nearer (taller), the left farther. */
    private val tilted = arrayOf(p(10.0, 20.0), p(310.0, -5.0), p(310.0, 245.0), p(10.0, 220.0))

    private fun start(ref: LumaGrid): SceneTracker {
        val t = SceneTracker()
        assertTrue(t.start(ref, w) >= 20)
        return t
    }

    @Test fun aShiftMovesTheBox() {
        val ref = scene(1)
        val t = start(ref).update(warp(ref, shifted))
        assertNotNull(t)
        val b = t!!.box(Box(100f, 80f, 160f, 140f))!!
        assertEquals(112.0, b.x1.toDouble(), 3.0); assertEquals(88.0, b.y1.toDouble(), 3.0)
    }

    @Test fun aTiltIsFollowedAndChangesTheBoxShape() {
        val ref = scene(2)
        val t = start(ref).update(warp(ref, tilted))
        assertNotNull(t)
        // the box centre should land where the corner homography puts it
        val e = Homography.map(cornerHomography(tilted), 160.0, 120.0)!!
        val b = t!!.box(Box(150f, 110f, 170f, 130f))!!
        assertEquals(e[0], (b.x1 + b.x2) / 2.0, 4.0); assertEquals(e[1], (b.y1 + b.y2) / 2.0, 4.0)
    }

    /** A long move with a tilt, further than the flow's search window reaches in one step. */
    private val far = arrayOf(p(-170.0, 70.0), p(150.0, 50.0), p(150.0, 235.0), p(-170.0, 225.0))

    @Test fun theSceneIsFoundAgainAfterAnUnrelatedViewAndALongMove() {
        val ref = scene(3)
        val t = start(ref)
        assertNotNull(t.update(warp(ref, shifted)))
        val other = scene(99)
        repeat(8) { t.update(other) }
        assertTrue("not given up yet", !t.lost)
        val back = t.update(warp(ref, far))
        assertNotNull(back)
        assertTrue("reacquired by descriptors", t.reacquired >= 1)
        val e = Homography.map(back!!.h, 160.0, 120.0)!!
        assertEquals(1.0, back.k, 1e-9)
        assertTrue("centre moved left", e[0] < 0 && e[1] > 100)
    }
}

package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class BoxTrackerTest {
    /** A big textured scene; a "camera view" is a window of it, so moving the phone is moving the window. */
    private class Scene(val w: Int = 400, val h: Int = 300, seed: Int = 7) {
        val px = IntArray(w * h)
        init {
            val r = Random(seed)
            for (i in px.indices) px[i] = r.nextInt(256)
            // Neighbouring cells of a real picture are alike: blur the noise (three passes of a 3 x 3 mean) and stretch it back.
            repeat(3) {
                val src = px.copyOf()
                for (y in 1 until h - 1) for (x in 1 until w - 1) {
                    var sum = 0
                    for (dy in -1..1) for (dx in -1..1) sum += src[(y + dy) * w + x + dx]
                    px[y * w + x] = sum / 9
                }
            }
            val lo = px.min(); val hi = px.max()
            for (i in px.indices) px[i] = 30 + (px[i] - lo) * 190 / (hi - lo)
        }
        fun view(ox: Int, oy: Int, vw: Int = 160, vh: Int = 120, gain: Double = 1.0, bias: Int = 0): LumaGrid =
            LumaGrid(vw, vh, IntArray(vw * vh) { ((px[(oy + it / vw) * w + ox + it % vw] * gain) + bias).toInt().coerceIn(0, 255) })
    }

    private val item = Box(60f, 40f, 100f, 80f)          // 40 x 40 cells in the first view

    private fun tracker(ref: LumaGrid, vararg boxes: Box): BoxTracker =
        BoxTracker().also { assertEquals(boxes.size, it.start(ref, boxes.toList())) }

    @Test
    fun theFirstLiveFrameIsSearchedWholeSoTheItemIsFoundWhereTheCameraMovedTo() {
        val s = Scene()
        val t = tracker(s.view(100, 80), item)
        val res = t.update(s.view(130, 100))            // the phone moved while the model thought: item is 30 left, 20 up
        val r = res.single()
        assertTrue(r.located)
        assertEquals(30f, r.box.x1, 0f); assertEquals(20f, r.box.y1, 0f)
        assertEquals(40f, r.box.width, 0f); assertEquals(40f, r.box.height, 0f)
    }

    @Test
    fun aSlowWalkOverFiveSecondsStaysOnTheItem() {
        val s = Scene()
        val t = tracker(s.view(100, 80), item)
        var ox = 100; var oy = 80
        var last: BoxTracker.Tracked? = null
        for (step in 1..50) {                           // 10 frames a second for 5 s, 2 cells every few frames
            if (step % 3 == 0) { ox += 2; oy += 1 }
            last = t.update(s.view(ox, oy)).single()
            assertTrue("lost at step $step", last.located)
        }
        // item sits at scene (160, 120); the view is at (ox, oy)
        assertEquals((160 - ox).toFloat(), last!!.box.x1, 1f)
        assertEquals((120 - oy).toFloat(), last.box.y1, 1f)
    }

    @Test
    fun aBrightnessChangeDoesNotLoseIt() {
        val s = Scene()
        val t = tracker(s.view(100, 80), item)
        assertTrue(t.update(s.view(100, 80, bias = 35)).single().located)
        assertTrue(t.update(s.view(104, 82, bias = 35)).single().located)
    }

    @Test
    fun anItemThatLeavesIsLostAfterThreeMissesAndTheTrackerGoesQuiet() {
        val s = Scene()
        val t = tracker(s.view(100, 80), item)
        assertTrue(t.update(s.view(100, 80)).single().located)
        val other = Scene(seed = 99)                    // somewhere else entirely
        repeat(2) { assertFalse(t.update(other.view(100, 80)).single().lost) }
        val gone = t.update(other.view(100, 80)).single()
        assertTrue(gone.lost && !gone.located)
        assertFalse(t.active)
    }

    @Test
    fun aBoxThatNeverMatchesStaysUnlocatedNotLost() {
        val s = Scene()
        val t = tracker(s.view(100, 80), item)
        val r = t.update(Scene(seed = 5).view(100, 80)).single()
        assertFalse(r.located); assertFalse(r.lost)     // the screen gives up after its own timeout
        assertTrue(t.active)
    }

    @Test
    fun twoIdenticalItemsAreTooAmbiguousForTheFirstSearch() {
        // A look-alike 50 cells to the right of the item, at an even and an odd offset (the search steps by 2).
        for (extra in listOf(50, 51)) {
            val s = Scene()
            for (y in 0 until 40) for (x in 0 until 40) s.px[(120 + y) * s.w + 160 + extra + x] = s.px[(120 + y) * s.w + 160 + x]
            val t = tracker(s.view(100, 80), item)
            val r = t.update(s.view(100, 80)).single()
            assertFalse("two bottles that look the same must not be guessed between (offset $extra)", r.located)
        }
    }

    @Test
    fun flatOrTinyBoxesAreNotTracked() {
        val flat = LumaGrid(160, 120, IntArray(160 * 120) { 120 })
        val t = BoxTracker()
        assertEquals(0, t.start(flat, listOf(Box(10f, 10f, 60f, 60f))))
        val s = Scene()
        assertEquals(0, t.start(s.view(0, 0), listOf(Box(10f, 10f, 14f, 14f))))      // 4 x 4 cells
        assertEquals(1, t.start(s.view(0, 0), listOf(Box(10f, 10f, 14f, 14f), Box(20f, 20f, 60f, 60f))))
    }

    @Test
    fun severalBoxesAreFollowedIndependentlyAndKeepTheirIndex() {
        val s = Scene()
        val a = Box(10f, 10f, 50f, 50f); val b = Box(90f, 60f, 130f, 100f)
        val t = tracker(s.view(100, 80), a, b)
        val res = t.update(s.view(105, 83)).sortedBy { it.index }
        assertEquals(listOf(0, 1), res.map { it.index })
        assertTrue(res.all { it.located })
        assertEquals(5f, res[0].box.x1, 0f); assertEquals(85f, res[1].box.x1, 0f)
        assertTrue(abs(res[1].box.y1 - 57f) < 0.5f)
    }

    @Test
    fun aBoxPartlyOffTheFrameIsClampedToTheGrid() {
        val s = Scene()
        val t = BoxTracker()
        assertEquals(1, t.start(s.view(100, 80), listOf(Box(130f, 90f, 200f, 150f))))   // runs past the 160 x 120 grid
        val r = t.update(s.view(100, 80)).single()
        assertTrue(r.box.x2 <= 160f && r.box.y2 <= 120f)
    }
}

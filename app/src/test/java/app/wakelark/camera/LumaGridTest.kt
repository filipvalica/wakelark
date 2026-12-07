package app.wakelark.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LumaGridTest {
    private fun grid(w: Int, h: Int, f: (Int, Int) -> Int) = LumaGrid(w, h, IntArray(w * h) { f(it % w, it / w) })

    @Test
    fun shrinkAveragesTheCellsEachNewCellCovers() {
        val g = grid(4, 2) { x, _ -> if (x < 2) 10 else 50 }
        val s = g.shrink(2, 1)
        assertArrayEquals(intArrayOf(10, 50), s.v.copyOf(2))
        assertEquals(g, g.shrink(4, 2))
        // 160 x 120 down to 64 x 48 keeps a flat area flat and a half-and-half split in the middle.
        val half = grid(160, 120) { x, _ -> if (x < 80) 0 else 200 }.shrink(64, 48)
        assertEquals(0, half[10, 5]); assertEquals(200, half[60, 40])
    }

    @Test
    fun rotateTurnsClockwiseLikeImageInfoRotationDegrees() {
        // 3 wide, 2 high:  1 2 3 / 4 5 6
        val g = LumaGrid(3, 2, intArrayOf(1, 2, 3, 4, 5, 6))
        val r90 = g.rotate(90)
        assertEquals(2, r90.w); assertEquals(3, r90.h)
        assertArrayEquals(intArrayOf(4, 1, 5, 2, 6, 3), r90.v)
        assertArrayEquals(intArrayOf(6, 5, 4, 3, 2, 1), g.rotate(180).v)
        val r270 = g.rotate(270)
        assertArrayEquals(intArrayOf(3, 6, 2, 5, 1, 4), r270.v)
        assertEquals(g, g.rotate(0)); assertEquals(g, g.rotate(360))
        assertArrayEquals(g.v, g.rotate(90).rotate(270).v)
        assertArrayEquals(g.v, g.rotate(-90).rotate(90).v)
    }

    @Test
    fun fromPlaneSamplesEveryNthPixelAndSkipsBytesPastTheLimit() {
        // 8 x 4 plane, rowStride 10 (padding), pixelStride 1; value = x + 10 * y
        val bytes = IntArray(40) { (it % 10) + 10 * (it / 10) }
        val g = LumaGrid.fromPlane(8, 4, 10, 1, 40, 4) { bytes[it] }
        assertEquals(4, g.w); assertEquals(2, g.h)        // step 2
        assertEquals(0, g[0, 0]); assertEquals(2, g[1, 0]); assertEquals(26, g[3, 1])
        val cut = LumaGrid.fromPlane(8, 4, 10, 1, 20, 4) { bytes[it] }
        assertEquals(0, cut[3, 1])                        // row 2 starts at byte 20: past the limit
    }

    @Test
    fun meanAbsDiffAndArgbLuma() {
        val a = grid(4, 4) { _, _ -> 100 }
        val b = grid(4, 4) { x, _ -> if (x < 2) 100 else 110 }
        assertEquals(5.0, LumaGrid.meanAbsDiff(a, b), 1e-9)
        assertTrue(LumaGrid.meanAbsDiff(a, grid(2, 2) { _, _ -> 0 }) > 1e6)
        val px = intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFFFF0000.toInt(), 0xFF00FF00.toInt())
        assertArrayEquals(intArrayOf(0, 255, 76, 149), LumaGrid.fromArgb(px, 2, 2).v)
    }

    @Test
    fun sharpnessIsHigherOnCrispEdgesThanOnABlur() {
        val crisp = grid(40, 30) { x, _ -> if ((x / 4) % 2 == 0) 0 else 255 }
        val blur = grid(40, 30) { x, _ -> (127 + 127 * kotlin.math.sin(x / 8.0)).toInt() }
        assertTrue(crisp.sharpness() > 10 * blur.sharpness())
    }
}

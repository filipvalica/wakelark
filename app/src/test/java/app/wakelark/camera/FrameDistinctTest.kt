package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real 64 x 48 luma grids from the 2026-11-05 drive (src/test/resources/burst_frames.txt). */
class FrameDistinctTest {
    private val frames: Map<String, LumaGrid> = javaClass.classLoader!!.getResourceAsStream("burst_frames.txt")!!.bufferedReader().readLines()
        .filter { !it.startsWith("#") && it.isNotBlank() }
        .associate { line ->
            val (name, data) = line.split(' ', limit = 2)
            name to LumaGrid(64, 48, data.split(',').map { it.toInt() }.toIntArray())
        }

    private fun f(name: String) = frames.getValue(name)

    @Test
    fun aHandHeldStillPhoneIsOneViewEvenWithExposureDrift() {
        for (i in 0..3) for (j in i + 1..3) {
            assertFalse("hold$i vs hold$j", FrameDistinct.isNewView(f("hold$i"), f("hold$j")))
        }
        // The old cell-for-cell test called these 4 different views (mean difference 8 to 30).
        assertTrue(LumaGrid.meanAbsDiff(f("hold0"), f("hold3")) > 10.0)
    }

    @Test
    fun aShortPanOfAFewPercentIsStillOneView() {
        for (i in 0..3) for (j in i + 1..3) {
            assertFalse("small$i vs small$j", FrameDistinct.isNewView(f("small$i"), f("small$j")))
        }
    }

    @Test
    fun aSweepOfAQuarterFrameOrMoreIsAnotherViewEachStep() {
        for (i in 0..2) assertTrue("sweep$i -> ${i + 1}", FrameDistinct.isNewView(f("sweep$i"), f("sweep${i + 1}")))
        assertTrue(FrameDistinct.isNewView(f("sweep0"), f("sweep3")))
    }

    @Test
    fun aDifferentSceneIsAnotherViewWhateverTheSlide() {
        assertTrue(FrameDistinct.isNewView(f("hold0"), f("small0")))
        val m = FrameDistinct.best(f("hold0"), f("small0"))!!
        assertTrue("residual ${m.residual}", m.residual > 0.5)
    }

    @Test
    fun theSlideIsMeasuredAsAFractionOfTheFrame() {
        val m = FrameDistinct.best(f("sweep0"), f("sweep1"))!!
        assertEquals(0.31, m.shift, 0.06)   // 20 of 64 cells
        assertTrue(m.residual < 0.3)
    }

    @Test
    fun theBurstPickerKeepsOneFrameForAHoldAndOnePerStepForASweep() {
        val hold = BurstPicker<String>(0, LookBurst.plan("look along the shelf").config)
        for (i in 0..3) hold.offer(i * 333L, 120.0, f("hold$i"), "h$i")
        assertEquals(listOf("h0"), hold.result())
        val sweep = BurstPicker<String>(0, LookBurst.plan("look along the shelf").config)
        for (i in 0..3) sweep.offer(i * 333L, 120.0, f("sweep$i"), "s$i")
        assertEquals(listOf("s0", "s1", "s2", "s3"), sweep.result())
    }

    @Test
    fun sizesThatDifferAreAlwaysAnotherView() {
        assertTrue(FrameDistinct.isNewView(f("hold0"), LumaGrid(32, 24, IntArray(32 * 24))))
        assertEquals(null, FrameDistinct.best(f("hold0"), LumaGrid(32, 24, IntArray(32 * 24))))
    }

    @Test
    fun twoFlatFramesAreTheSameViewAndFlatAgainstTexturedIsNot() {
        val flat = LumaGrid(64, 48, IntArray(64 * 48) { 90 })
        val flat2 = LumaGrid(64, 48, IntArray(64 * 48) { 140 })
        assertFalse(FrameDistinct.isNewView(flat, flat2))
        assertTrue(FrameDistinct.isNewView(flat, f("hold0")))
    }
}

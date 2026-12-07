package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameSelectorTest {
    @Test
    fun sharpestInTheSecondBeforeTheEndOfSpeech() {
        val s = FrameSelector<String>(capacity = 6, windowMs = 1_000)
        s.offer(0, 900.0, "old but sharp")
        s.offer(1_500, 40.0, "blurred")
        s.offer(1_800, 300.0, "sharp")
        s.offer(2_100, 50.0, "blurred again")
        s.offer(2_600, 999.0, "after he stopped")
        assertEquals("sharp", s.best(2_200))
    }

    @Test
    fun pickPrefersAFrameSinceTheChangeButNeverReturnsNullWhileOlderOnesExist() {
        val s = FrameSelector<String>()
        s.offer(1_000, 10.0, "before zoom")
        assertEquals("before zoom", s.pick(sinceMs = 1_500, endMs = 1_400))   // nothing newer yet, buffer kept
        s.offer(1_600, 5.0, "after zoom")
        assertEquals("after zoom", s.pick(1_500, 1_400))
        assertNull(FrameSelector<String>().pick(0, 0))
    }

    @Test
    fun fallsBackToTheNewestAndStaysBounded() {
        val s = FrameSelector<Int>(capacity = 3, windowMs = 1_000)
        assertNull(s.best(0))
        for (i in 0 until 10) s.offer(i * 100L, i.toDouble(), i)
        assertEquals(9, s.best(50_000))    // nothing in the window: newest
        assertEquals(9, s.best(950))
        s.offer(10_000, 0.0, 99)
        assertEquals(99, s.best(10_000))   // oldest dropped, capacity holds
    }

    @Test
    fun laplacianSeesEdgesNotFlatOrSmooth() {
        val w = 32; val h = 32
        val flat = IntArray(w * h) { 128 }
        val checker = IntArray(w * h) { i -> if ((i % w / 2 + i / w / 2) % 2 == 0) 0 else 255 }
        val ramp = IntArray(w * h) { i -> (i % w) * 8 }
        assertEquals(0.0, FrameSelector.laplacianVariance(flat, w, h), 1e-9)
        assertTrue(FrameSelector.laplacianVariance(checker, w, h) > 100 * (FrameSelector.laplacianVariance(ramp, w, h) + 1))
        assertEquals(0.0, FrameSelector.laplacianVariance(IntArray(4), 2, 2), 1e-9)
    }

    @Test
    fun bestSinceIgnoresFramesFromBeforeTheChange() {
        val f = FrameSelector<String>()
        f.offer(100, 50.0, "sharp-old")
        f.offer(200, 10.0, "blurry-old")
        assertNull(f.bestSince(300))
        f.offer(350, 5.0, "soft-new")
        f.offer(400, 9.0, "better-new")
        assertEquals("better-new", f.bestSince(300))
        assertEquals("better-new", f.bestSince(400))
        assertNull(f.bestSince(401))
    }
}

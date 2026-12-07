package app.wakelark.camera

import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchGateTest {
    private fun flat(v: Int) = LumaGrid(64, 48, IntArray(64 * 48) { v })
    private val interval = 12_000L

    /** Runs frames every 300 ms of the same grid from [from] for [ms]; returns the time of the first fire, or null. */
    private fun feed(g: WatchGate, grid: LumaGrid, from: Long, ms: Long, sharp: Double = 100.0, every: Long = 300L, intervalMs: Long = interval): Long? {
        var t = from
        while (t <= from + ms) {
            if (g.offer(t, grid, sharp, intervalMs)) return t
            t += every
        }
        return null
    }

    @Test
    fun aStillBenchNeverFires() {
        val g = WatchGate()
        assertNull(feed(g, flat(100), 0, 600_000))
    }

    @Test
    fun aChangeThatHoldsStillFiresAfterHalfASecond() {
        val g = WatchGate()
        assertNull(feed(g, flat(100), 0, 3_000))          // baseline
        val t = feed(g, flat(130), 20_000, 5_000)         // the scene changed and stays
        assertTrue(t != null && t >= 20_000 + 500 && t <= 20_000 + 1_500)
    }

    @Test
    fun aHandPassingThroughIsForgotten() {
        val g = WatchGate()
        feed(g, flat(100), 0, 3_000)
        // changed for a second, then back to the baseline before it ever held still
        var t = 20_000L
        var v = 100
        var fired = false
        while (t < 21_500) { v += 15; fired = fired or g.offer(t, flat(v), 100.0, interval); t += 300 }   // keeps moving
        assertFalse(fired)
        assertNull(feed(g, flat(100), t, 5_000))
    }

    @Test
    fun theIntervalCapHoldsAFiringFrameUntilItPasses() {
        val g = WatchGate()
        feed(g, flat(100), 0, 3_000)
        val first = feed(g, flat(140), 20_000, 3_000)!!
        g.sent(first)
        // a new change right away: still, changed against the new reference, but inside the cap
        assertNull(feed(g, flat(190), first + 300, 5_000))
        val later = feed(g, flat(190), first + 5_300, 10_000)
        assertTrue(later != null && later >= first + interval)
    }

    @Test
    fun aBlurredFrameDoesNotFireButASharpOneAfterItDoes() {
        val g = WatchGate()
        feed(g, flat(100), 0, 3_000, sharp = 100.0)
        assertNull(feed(g, flat(140), 20_000, 3_000, sharp = 20.0))     // a fifth of the sharpest seen, under the ratio
        assertTrue(feed(g, flat(140), 24_000, 3_000, sharp = 100.0) != null)
    }

    @Test
    fun aSnoozeKeepsThePendingChangeButWaits() {
        val g = WatchGate()
        feed(g, flat(100), 0, 3_000)
        val t = feed(g, flat(140), 20_000, 3_000)!!
        g.snooze(t, 2_000)
        assertNull(feed(g, flat(140), t + 300, 1_500))
        assertTrue(feed(g, flat(140), t + 2_100, 2_000) != null)
    }

    @Test
    fun aFrameSentForAQuestionBecomesTheReference() {
        val g = WatchGate()
        feed(g, flat(100), 0, 3_000)
        g.offer(20_000, flat(140), 100.0, interval)
        g.sent(20_000)                                    // the user asked: that frame went out
        assertNull(feed(g, flat(140), 40_000, 5_000))     // nothing differs from what was sent
    }

    @Test
    fun aDifferentGridSizeRestartsTheBaselineInsteadOfFiring() {
        val g = WatchGate()
        feed(g, flat(100), 0, 3_000)
        assertFalse(g.offer(30_000, LumaGrid(48, 64, IntArray(48 * 64) { 200 }), 100.0, interval))   // phone turned
    }

    @Test
    fun resetForgetsEverything() {
        val g = WatchGate()
        feed(g, flat(100), 0, 3_000)
        g.reset()
        assertNull(feed(g, flat(200), 10_000, 5_000))      // 200 is the new baseline
    }
}

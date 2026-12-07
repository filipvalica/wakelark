package app.wakelark.diag

import app.wakelark.wakeword.SpeechBursts.Burst
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MissCaptureTest {
    // chunk = 100 ms
    private fun burst(start: Long, chunks: Int, peak: Float = -20f) = Burst(start, start + chunks - 1, peak)

    @Test fun anEarlierTryBeforeTheWorkingOneIsALikelyMiss() {
        val m = MissCapture()
        m.onBurst(burst(10, 12), 22)       // 1.0-2.2 s: missed try
        m.onBurst(burst(60, 12), 72)       // 6.0-7.2 s: the phrase that worked
        val found = m.onDetection(nowChunk = 80, ownBurstOpen = false)
        assertEquals(listOf(burst(10, 12)), found)
    }

    @Test fun theBurstStillGoingIsTheWorkingOneSoAllEarlierBurstsCount() {
        val m = MissCapture()
        m.onBurst(burst(10, 12), 22)
        val found = m.onDetection(nowChunk = 60, ownBurstOpen = true)
        assertEquals(1, found.size)
    }

    @Test fun nothingBeforeMeansNothingToFile() {
        val m = MissCapture()
        m.onBurst(burst(60, 12), 72)
        assertTrue(m.onDetection(80, false).isEmpty())
        assertTrue(m.onDetection(80, true).isEmpty())
    }

    @Test fun burstsOlderThanTheWindowAreForgotten() {
        val m = MissCapture()
        m.onBurst(burst(10, 12), 22)
        m.onBurst(burst(300, 12), 312)
        // detection about 30 s after the first burst, past the window
        assertTrue(m.onDetection(nowChunk = 315, ownBurstOpen = true).none { it.startChunk == 10L })
    }

    @Test fun aLongConversationAndAClickAreNotTries() {
        val m = MissCapture()
        m.onBurst(burst(10, 3), 13)         // 300 ms
        m.onBurst(burst(20, 38), 58)        // 3.8 s
        m.onBurst(burst(100, 12), 112)      // the working one
        assertTrue(m.onDetection(120, false).isEmpty())
    }

    @Test fun aPauseSplitPhraseIsNotCountedAsAMiss() {
        val m = MissCapture()
        m.onBurst(burst(50, 6), 56)         // "hey" 5.0-5.6
        m.onBurst(burst(60, 6), 66)         // "isaac" after a 400 ms pause: the working one
        assertTrue(m.onDetection(72, false).isEmpty())
    }

    @Test fun atMostThreePerDetectionAndTheyAreForgottenAfter() {
        val m = MissCapture()
        for (i in 0 until 5) m.onBurst(burst(5L + i * 20, 10), 15L + i * 20)
        m.onBurst(burst(110, 10), 120)
        val found = m.onDetection(125, false)
        assertEquals(3, found.size)
        assertTrue(m.onDetection(126, false).isEmpty())
    }

    @Test fun sliceMapsBurstsOntoTheRingSnapshot() {
        val m = MissCapture()
        val chunk = 1600
        val ring = 12 * 16_000
        // detection at chunk 200, burst chunks 150..161 -> 3.9 s .. 5.0 s before the end
        val r = m.slice(burst(150, 12), nowChunk = 200, snapshotSize = ring, chunkSamples = chunk)
        assertNotNull(r)
        val endExcl = ring - (200 - 161) * chunk
        val start = ring - (200 - 150 + 1) * chunk
        assertEquals(start - 16_000, r!!.first)
        assertEquals(endExcl + 12_800 - 1, r.last)
    }

    @Test fun sliceKeepsWhatIsLeftAtTheRingEdgeAndDropsWhatFellOff() {
        val m = MissCapture()
        val ring = 12 * 16_000
        // burst inside the ring, but its 1 s lead-in pad starts before the ring
        val partial = m.slice(burst(85, 12), nowChunk = 200, snapshotSize = ring, chunkSamples = 1600)
        // burst fully gone
        assertNull(m.slice(burst(10, 12), nowChunk = 200, snapshotSize = ring, chunkSamples = 1600))
        assertEquals(0, partial!!.first)
        assertTrue(partial.last < ring)
    }

    @Test fun metaNamesTheMissAndKeepsSettings() {
        val m = MissCapture()
        val t = m.meta(burst(10, 12, -22.4f), 6.24f, "gain=1.5, route=phone")
        assertEquals("likely miss, burst 1.2 s peak -22 dBFS, wake heard 6.2 s later, gain=1.5, route=phone", t)
    }
}

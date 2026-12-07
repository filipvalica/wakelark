package app.wakelark.wakeword

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechBurstsTest {
    /** Feeds [levels] (one per chunk) from chunk [from]; returns the bursts that ended. */
    private fun feed(b: SpeechBursts, levels: List<Float>, from: Long = 0): List<SpeechBursts.Burst> =
        levels.mapIndexedNotNull { i, db -> b.add(from + i, db, db + 6f) }

    private fun quiet(n: Int, db: Float = -50f) = List(n) { db }
    private fun loud(n: Int, db: Float = -30f) = List(n) { db }

    @Test fun aSpokenPhraseIsOneBurst() {
        val b = SpeechBursts()
        val found = feed(b, quiet(30) + loud(12) + quiet(10))
        assertEquals(1, found.size)
        assertEquals(30L, found[0].startChunk)
        assertEquals(41L, found[0].endChunk)
        assertEquals(12, found[0].chunks)
        assertEquals(-24f, found[0].peakDb, 0.01f)
    }

    @Test fun aShortPauseInsideThePhraseDoesNotSplitIt() {
        val b = SpeechBursts()
        val found = feed(b, quiet(30) + loud(5) + quiet(3) + loud(6) + quiet(10))
        assertEquals(1, found.size)
        assertEquals(14, found[0].chunks)
    }

    @Test fun aLongPauseMakesTwoBursts() {
        val b = SpeechBursts()
        val found = feed(b, quiet(30) + loud(8) + quiet(12) + loud(8) + quiet(10))
        assertEquals(2, found.size)
    }

    @Test fun aClickIsNotSpeech() {
        assertTrue(feed(SpeechBursts(), quiet(30) + loud(2) + quiet(10)).isEmpty())
    }

    @Test fun aConversationIsNotABurst() {
        assertTrue(feed(SpeechBursts(), quiet(30) + loud(60) + quiet(10)).isEmpty())
    }

    @Test fun carNoiseWithSmallMarginStillFindsSpeech() {
        // 2026-11-03 drive: floor -17, speech about 10 dB above it.
        val b = SpeechBursts()
        val found = feed(b, quiet(40, -27f) + loud(12, -17f) + quiet(10, -27f))
        assertEquals(1, found.size)
    }

    @Test fun steadyNoiseIsNotSpeech() {
        assertTrue(feed(SpeechBursts(), quiet(200, -20f)).isEmpty())
    }

    @Test fun silenceBelowTheMinimumIsIgnored() {
        // A tiny rise from -90 to -75 dBFS is not speech.
        assertTrue(feed(SpeechBursts(), quiet(30, -90f) + loud(10, -75f) + quiet(10, -90f)).isEmpty())
    }

    @Test fun chunkNumbersCanSkipAndStayAligned() {
        val b = SpeechBursts()
        var found: SpeechBursts.Burst? = null
        // chunks 100..139 quiet except 120..131 loud, numbered by the caller
        for (i in 100L..145L) {
            val db = if (i in 120L..131L) -30f else -50f
            b.add(i, db, db)?.let { found = it }
        }
        assertNotNull(found)
        assertEquals(120L, found!!.startChunk)
        assertEquals(131L, found!!.endChunk)
    }

    @Test fun inBurstAndFlush() {
        val b = SpeechBursts()
        feed(b, quiet(30))
        assertFalse(b.inBurst)
        feed(b, loud(5), from = 30)
        assertTrue(b.inBurst)
        assertNotNull(b.flush())
        assertNull(b.flush())
    }
}

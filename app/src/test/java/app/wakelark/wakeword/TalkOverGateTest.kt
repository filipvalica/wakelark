package app.wakelark.wakeword

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TalkOverGateTest {
    private fun feed(levels: List<Float>): Boolean {
        val t = TalkOverGate()
        return levels.withIndex().any { (i, db) -> t.add(db, 1_000L + i * 100L) }
    }

    @Test fun sustainedSpeechTriggers() = assertTrue(feed(List(8) { -60f } + List(4) { -30f }))
    @Test fun aShortSoundDoesNot() = assertFalse(feed(List(8) { -60f } + listOf(-30f, -30f, -60f, -30f, -60f)))
    // Isaac's own voice leaking into the earbud mic, faint after echo cancelling.
    @Test fun quietLeakOfTheReplyDoesNot() = assertFalse(feed(List(8) { -62f } + List(10) { -48f }))
    @Test fun theFirstMomentsAreIgnored() = assertFalse(feed(List(5) { -25f }))

    @Test
    fun floorIsMeasuredDuringTheReplyNotOnlyInQuiet() {
        // 6 s of steady street noise at -45 (the old 3 s minimum would sit at the quietest gap): speech at -25 is only 20 over it.
        val street = List(60) { -45f }
        assertTrue(feed(street + List(4) { -25f }))
        // The same -45 floor with a car at -33 (12 over) is not speech.
        assertFalse(feed(street + List(10) { -33f }))
    }

    @Test
    fun aBurstDoesNotTeachTheFloorThatSpeechIsNormal() {
        val t = TalkOverGate()
        var now = 1_000L
        repeat(40) { t.add(-62f, now); now += 100 }
        // Two chunks of a loud burst, then calm: the floor stays low.
        t.add(-30f, now); now += 100; t.add(-30f, now); now += 100
        repeat(5) { t.add(-62f, now); now += 100 }
        assertTrue(t.floor() <= -60f)
    }

    @Test
    fun loggedTrafficBurstsOfOneOrTwoChunksNeverTrigger() {
        // 2026-10-30 16:08-16:12: peaks -27..-39 dBFS over floors -59..-74, each a passing car.
        val peaks = listOf(-27f, -31f, -35f, -39f, -33f, -29f)
        val seq = mutableListOf<Float>()
        for (p in peaks) { seq += List(12) { -66f }; seq += listOf(p, p) }
        assertFalse(feed(seq))
    }

    @Test
    fun aCarThatStaysLongerThanThreeChunksStillTriggersTheGateAndIsLeftToTheNoiseHelper() {
        val seq = List(40) { -66f } + List(5) { -33f }
        assertTrue(feed(seq))
    }
}

class NoiseLevelTest {
    private fun run(levels: List<Float>, startMs: Long = 1_000L): List<Boolean?> {
        val n = NoiseLevel()
        return levels.withIndex().map { (i, db) -> n.add(db, startMs + i * 100L) }
    }

    @Test
    fun quietRoomStaysNormal() = assertTrue(run(List(150) { -62f }).all { it == null })

    @Test
    fun steadyLoudRoadNoiseGoesHigh() {
        val r = run(List(40) { -40f })
        assertTrue(r.contains(true))
    }

    @Test
    fun repeatedCarsAtQuietBaseGoHigh() {
        // Floor -66 with a -35 pass every second: the logged street.
        val seq = mutableListOf<Float>()
        repeat(8) { seq += List(8) { -66f }; seq += listOf(-35f, -34f) }
        assertTrue(run(seq).contains(true))
    }

    @Test
    fun oneWakePhraseInQuietIsNotNoise() {
        val seq = List(50) { -64f } + List(6) { -30f } + List(60) { -64f }
        assertTrue(run(seq).all { it == null })
    }

    @Test
    fun backToNormalOnlyAfterEightCalmSeconds() {
        val n = NoiseLevel()
        var now = 1_000L
        repeat(60) { n.add(-40f, now); now += 100 }
        assertTrue(n.high)
        // A quiet gap between cars does not flip it.
        repeat(30) { n.add(-70f, now); now += 100 }
        assertTrue(n.high)
        var cleared: Boolean? = null
        repeat(140) { n.add(-70f, now)?.let { cleared = it }; now += 100 }
        assertEquals(false, cleared)
        assertFalse(n.high)
    }

    @Test
    fun calmCountsInElapsedTimeAcrossTheGapsOfAConversation() {
        // Quiet room, but the mic only listens for 2.5 s at a time with 3.5 s of speech recognition between.
        val n = NoiseLevel()
        var now = 1_000L
        repeat(60) { n.add(-40f, now); now += 100 }
        assertTrue(n.high)
        var cleared: Boolean? = null
        repeat(5) {
            now += 3_500
            repeat(25) { n.add(-70f, now)?.let { c -> cleared = c }; now += 100 }
        }
        assertEquals(false, cleared)
        assertFalse(n.high)
    }

    @Test
    fun loudAfterAGapRestartsTheCalmClock() {
        val n = NoiseLevel()
        var now = 1_000L
        repeat(60) { n.add(-40f, now); now += 100 }
        repeat(2) {
            now += 3_500
            repeat(25) { n.add(-70f, now); now += 100 }
        }
        now += 3_500
        repeat(60) { n.add(-40f, now); now += 100 }
        repeat(25) { n.add(-70f, now); now += 100 }
        assertTrue(n.high)
    }

    @Test
    fun aLongSilenceStartsOver() {
        val n = NoiseLevel()
        var now = 1_000L
        repeat(60) { n.add(-40f, now); now += 100 }
        now += 10_000
        assertNull(n.add(-70f, now))
    }

    @Test
    fun logLinesNameTheChange() {
        assertEquals("Noise: high, talk-over paused", NoiseLevel.logLine(true, true))
        assertEquals("Noise: normal, talk-over on", NoiseLevel.logLine(false, true))
        assertEquals("Noise: high", NoiseLevel.logLine(true, false))
    }
}

class VoiceBandTest {
    private fun tone(hz: Double, n: Int = 1600) = FloatArray(n) { (0.3 * sin(2 * PI * hz * it / 16_000)).toFloat() }

    @Test
    fun engineRumbleIsCutAndSpeechPasses() {
        val rumble = VoiceBand().let { b -> b.levelDb(tone(60.0), 1600); b.levelDb(tone(60.0), 1600) }
        val speech = VoiceBand().let { b -> b.levelDb(tone(1000.0), 1600); b.levelDb(tone(1000.0), 1600) }
        assertTrue("rumble $rumble speech $speech", speech - rumble > 20f)
    }
}

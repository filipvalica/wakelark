package app.wakelark.wakeword

import app.wakelark.wakeword.KwsWakeWordEngine.DeadMic
import app.wakelark.wakeword.KwsWakeWordEngine.WakeGain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KwsWakeWordEngineTest {
    @Test
    fun quietSpeechIsRaisedCappedAndLoudSpeechLeftAlone() {
        val g = WakeGain()
        repeat(150) { g.update(-38f) }
        assertEquals(WakeGain.TARGET_DB + 38f, g.gainDb, 0.5f)
        val q = WakeGain()
        repeat(100) { q.update(-90f) }
        assertEquals(WakeGain.MAX_GAIN_DB, q.gainDb, 0.5f)
        val loud = WakeGain()
        repeat(100) { loud.update(-12f) }
        assertEquals(0f, loud.gainDb, 0.01f)
    }

    @Test
    fun gainDropsFastOnALoudOnsetAndRisesSlowly() {
        val g = WakeGain()
        repeat(100) { g.update(-50f) }
        g.update(-15f)
        assertTrue("one loud chunk cuts the gain by a good part", g.gainDb < 22f)
        val r = WakeGain()
        r.update(-20f)
        r.update(-60f)
        assertTrue("one quiet chunk barely raises it", r.gainDb < 1f)
    }

    @Test
    fun aCarriedGainIsCutToTheCeilingOnTheFirstChunkAndQuietNeverClimbsPastIt() {
        // 2026-11-13: arm started at 22 dB on a mic where the speaker peaks at -11 dBFS.
        val g = WakeGain(22f)
        g.ceilDb = 3f
        g.update(-60f)
        assertTrue("cut to the ceiling at once", g.gainDb <= 3f)
        repeat(200) { g.update(-90f) }
        assertEquals(3f, g.gainDb, 0.01f)
        g.ceilDb = WakeGain.MAX_GAIN_DB
        repeat(200) { g.update(-90f) }
        assertEquals(WakeGain.MAX_GAIN_DB, g.gainDb, 0.5f)
    }

    @Test
    fun v71TheCeilingIsFixedAt24AndNoCalibrationOrLoudPhraseCapsTheGain() {
        // Bench 2026-11-20: v69 behaviour. A calibrated start of 0 dB still climbs to 24 dB in quiet, and a loud peak is followed only by the normal fast fall.
        val g = WakeGain(0f)
        assertEquals(24f, g.ceilDb, 0f)
        repeat(400) { g.update(-90f) }
        assertEquals(24f, g.gainDb, 0.5f)
        g.update(-11f)   // want = -20 - -11 = -9, floored at 0; the fall is 30% of the gap a chunk
        assertEquals(24f * 0.7f, g.gainDb, 0.05f)
    }

    @Test
    fun samplesAreClippedAfterGain() {
        val g = WakeGain()
        val x = FloatArray(4) { 0.5f }
        repeat(60) { g.update(-60f) }
        g.apply(x, 4, -60f)
        assertTrue(x.all { it <= 1f })
    }

    @Test
    fun deadMicSkipsZerosAndRestartsTheDecoderAfterAGap() {
        val d = DeadMic()
        var t = 0L
        assertEquals(DeadMic.Verdict.LIVE, d.add(false, t))
        // A single zero chunk is skipped but does not restart the decoder.
        assertEquals(DeadMic.Verdict.SKIP, d.add(true, t + 100))
        assertEquals(DeadMic.Verdict.LIVE, d.add(false, t + 200))
        t = 1_000
        repeat(5) { assertEquals(DeadMic.Verdict.SKIP, d.add(true, t + it * 100L)) }
        assertEquals(DeadMic.Verdict.RESUMED, d.add(false, t + 500))
        assertEquals(500L, d.lastGapMs)
    }

    @Test
    fun longDeadStretchReopensTheMicAtMostEveryTenSeconds() {
        val d = DeadMic()
        val verdicts = (0 until 200).map { d.add(true, it * 100L) }
        // 20 s of zeros: reopened at 3 s, then not again before 13 s.
        assertEquals(2, verdicts.count { it == DeadMic.Verdict.REOPEN })
        assertEquals(DeadMic.Verdict.RESUMED, d.add(false, 20_000))
    }

    /**
     * Only "hey <assistant name>" gets generated spellings. "Hey Isaac" stays on keywords.txt as
     * in v38, and a custom phrase stays on Google speech recognition as in v38 (review 2026-10-29).
     */
    @Test
    fun onlyTheAssistantsOwnNameIsSpelled() {
        assertFalse(KwsWakeWordEngine.spellsPhrase("Hey Isaac", "Isaac"))
        assertFalse(KwsWakeWordEngine.spellsPhrase("hey isaac", "Max"))
        assertFalse(KwsWakeWordEngine.spellsPhrase("Hey Jarvis", "Isaac"))
        assertFalse(KwsWakeWordEngine.spellsPhrase("Hey Jarvis", "Max"))
        assertFalse(KwsWakeWordEngine.spellsPhrase("Max", "Max"))
        assertTrue(KwsWakeWordEngine.spellsPhrase("Hey Max", "Max"))
        assertTrue(KwsWakeWordEngine.spellsPhrase("hey, max!", "Max"))
        assertTrue(KwsWakeWordEngine.spellsPhrase("Hey Doctor Sam", "Doctor Sam"))
    }

    @Test
    fun gainStartsWhereTheLastArmEndedAndResetsForANewSetup() {
        val g = WakeGain(18f)
        assertEquals(18f, g.gainDb, 0f)
        repeat(20) { g.update(-12f) }   // loud speech: falls toward 0
        assertTrue(g.gainDb < 18f)
        g.reset(9f)
        assertEquals(9f, g.gainDb, 0f)
        // the old levels are forgotten: quiet now pulls it up from 9, not down from the loud window
        repeat(5) { g.update(-60f) }
        assertTrue(g.gainDb > 9f)
        assertEquals(WakeGain.MAX_GAIN_DB, WakeGain(99f).gainDb, 0f)
        assertEquals(0f, WakeGain(-5f).gainDb, 0f)
    }

    @Test
    fun threeDecodingStreamsSpreadOverTheModelBlock() {
        val o = KwsWakeWordEngine.STREAM_OFFSETS
        assertEquals(3, o.size)
        assertEquals(0, o[0])
        assertEquals(o.toList(), o.sorted())
        assertEquals(o.size, o.toSet().size)
        assertTrue("inside one 320 ms block", o.last() < 5_120)
        assertTrue("spread, not bunched", o.toList().zipWithNext().all { (a, b) -> b - a >= 1_000 })
    }

    @Test
    fun aStoppedOrReplacedLoopIsNoLongerLive() {
        val arm = KwsWakeWordEngine.Arm()
        val first = arm.begin()
        assertTrue(arm.live(first))
        arm.end()                       // stop(): the old loop is still loading its model
        assertFalse(arm.live(first))
        val second = arm.begin()        // startListening again
        assertTrue(arm.live(second))
        assertFalse(arm.live(first))    // the old loop and its late posts stay dead
        arm.begin()                     // a restart without a stop in between also retires the old loop
        assertFalse(arm.live(second))
    }
}

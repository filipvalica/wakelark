package app.wakelark.wakeword

import app.wakelark.wakeword.WakeCalibration.Event
import app.wakelark.wakeword.WakeCalibration.Phase
import app.wakelark.wakeword.WakeCalibration.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeCalibrationTest {
    private var now = 10_000L
    private var chunk = 0L
    private val events = ArrayList<Event>()

    /** Feeds [n] chunks at [db] (voice band the same), 100 ms apart. */
    private fun feed(c: WakeCalibration, n: Int, db: Float) {
        repeat(n) { c.onChunk(chunk++, db, db, now).also { if (it != Event.NONE) events.add(it) }; now += 100 }
    }

    /** Runs a calibration up to the start of the speaking part with the given quiet level. */
    private fun toSpeak(c: WakeCalibration, quietDb: Float = -55f) {
        assertTrue(c.begin(now))
        feed(c, 7 + 52, quietDb)
        assertEquals(Phase.SPEAK, c.phase)
        feed(c, 10, quietDb)  // the cue and the settle
    }

    /** One spoken try: 12 chunks (1.2 s) at [db], then 0.6 s quiet, the detection if [heard], then 1.4 s more quiet. */
    private fun say(c: WakeCalibration, db: Float, heard: Boolean) {
        feed(c, 12, db)
        feed(c, 6, -55f)
        if (heard) { val ev = c.onDetection(db + 6f, now); if (ev != Event.NONE) events.add(ev) }
        feed(c, 14, -55f)
    }

    @Test fun beginOnlyOnce() {
        val c = WakeCalibration()
        assertEquals(Phase.WAITING, c.phase)
        assertFalse(c.active)
        assertTrue(c.begin(now))
        assertFalse(c.begin(now))
        assertTrue(c.active)
    }

    @Test fun phasesFollowTheClock() {
        val c = WakeCalibration()
        c.begin(now)
        feed(c, 8, -55f)
        assertEquals(Phase.QUIET, c.phase)
        assertEquals(listOf(Event.QUIET_STARTED), events)
        feed(c, 52, -55f)
        assertEquals(Phase.SPEAK, c.phase)
        assertEquals(Event.SPEAK_STARTED, events.last())
    }

    @Test fun fiveHearingsFinishWithAGoodResultAndAGainFromTheSpeechLevel() {
        val c = WakeCalibration()
        toSpeak(c, quietDb = -62f)
        repeat(5) { say(c, db = -42f, heard = true) }
        assertEquals(Phase.DONE, c.phase)
        assertEquals(Event.FINISHED, events.last())
        val r = c.result!!
        assertEquals(Verdict.GOOD, r.verdict)
        assertEquals(5, r.detections)
        assertEquals(-62f, r.floorDb, 0.01f)
        assertEquals(-42f, r.speechPeakDb!!, 0.5f)
        assertEquals(22f, r.gainDb!!, 0.6f)          // -20 - (-42)
        assertEquals(20f, r.snrDb!!, 0.6f)
    }

    @Test fun triesTheModelMissedStillSetTheGain() {
        val c = WakeCalibration()
        toSpeak(c)
        say(c, -40f, heard = false); say(c, -40f, heard = false); say(c, -40f, heard = false); say(c, -40f, heard = true)
        feed(c, (WakeCalibration.SPEAK_MS / 100).toInt(), -55f)  // out of time
        val r = c.result!!
        assertEquals(Verdict.WEAK, r.verdict)
        assertEquals(1, r.detections)
        assertEquals(4, r.tries)
        assertNotNull(r.gainDb)
    }

    @Test fun nothingHeardAtAllGivesNoProfile() {
        val c = WakeCalibration()
        toSpeak(c)
        feed(c, (WakeCalibration.SPEAK_MS / 100).toInt() + 5, -55f)
        val r = c.result!!
        assertEquals(Verdict.NOTHING_HEARD, r.verdict)
        assertEquals(0, r.tries)
        assertNull(r.gainDb)
        assertEquals("I didn't hear anything. Check the microphone and try again.", c.summary("the phone mic alone"))
    }

    @Test fun missedTriesWithoutAHearingStillGiveAGainAndSayTheModelDidNotTrigger() {
        val c = WakeCalibration()
        toSpeak(c)
        repeat(4) { say(c, -38f, heard = false) }
        feed(c, (WakeCalibration.SPEAK_MS / 100).toInt(), -55f)
        val r = c.result!!
        assertEquals(Verdict.NOTHING_HEARD, r.verdict)
        assertEquals(4, r.tries)
        assertEquals(18f, r.gainDb!!, 0.6f)
        assertTrue(c.summary("the phone mic alone").contains("did not trigger"))
    }

    @Test fun gainIsClampedBetweenZeroAndTheMaximum() {
        val c = WakeCalibration()
        assertEquals(0f, c.gainFor(-5f), 0f)
        assertEquals(24f, c.gainFor(-70f), 0f)
        assertEquals(10f, c.gainFor(-30f), 0f)
    }

    @Test fun theCueAfterAHearingIsNotCountedAsATry() {
        val c = WakeCalibration()
        toSpeak(c)
        feed(c, 12, -40f); feed(c, 6, -55f)
        c.onDetection(-34f, now)
        feed(c, 4, -40f)      // the chirp, right after the hearing
        feed(c, 14, -55f)
        repeat(4) { say(c, -40f, heard = true) }
        assertEquals(5, c.result!!.detections)
        assertEquals(5, c.result!!.tries)
    }

    @Test fun detectionsOutsideTheSpeakingPartAreIgnored() {
        val c = WakeCalibration()
        c.begin(now)
        assertEquals(Event.NONE, c.onDetection(-30f, now))
        assertEquals(0, c.detections)
    }

    @Test fun cancelEndsItWithNoResult() {
        val c = WakeCalibration()
        c.begin(now)
        c.cancel()
        assertEquals(Phase.DONE, c.phase)
        assertNull(c.result)
        assertFalse(c.active)
        assertEquals("Calibration stopped.", c.summary("x"))
    }

    @Test fun theSpokenStepsSayParkedAndNameThePhrase() {
        val c = WakeCalibration("Hey Isaac")
        assertTrue(c.intro().contains("only when parked"))
        assertTrue(c.intro().contains("Hey Isaac five times"))
        assertFalse(c.intro().contains('—'))
        assertTrue(WakeCalibration("Hey Nova").intro().contains("Hey Nova five times"))
    }

    @Test fun summaryNamesTheSetupAndTheGain() {
        val c = WakeCalibration()
        toSpeak(c)
        repeat(5) { say(c, -42f, heard = true) }
        val s = c.summary("the headset mic with uconnect connected")
        assertTrue(s, s.startsWith("Done. I heard you 5 times on the headset mic with uconnect connected."))
        assertTrue(s, s.contains("starting gain to 22 decibels"))
    }
}

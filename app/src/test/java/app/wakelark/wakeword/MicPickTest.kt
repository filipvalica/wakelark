package app.wakelark.wakeword

import app.wakelark.audio.Mic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MicPickTest {
    private fun pass(mic: Mic, floor: Float, peak: Float?, detections: Int = 5, tries: Int = 5, gain: Float? = 10f) =
        MicPick.Pass(mic, floor, tries, detections, peak, gain)

    @Test fun phoneAloneUsesThePhoneWhenItHeardYou() {
        val p = MicPick.pick(null, pass(Mic.PHONE, -60f, -25f))
        assertEquals(Mic.PHONE, p.mic); assertEquals(MicPick.Reason.ONLY_PHONE, p.reason)
    }

    @Test fun phoneAloneThatHeardNothingPicksNothing() {
        assertNull(MicPick.pick(null, pass(Mic.PHONE, -60f, null, 0, 0, null)).mic)
        assertNull(MicPick.pick(null, null).mic)
    }

    @Test fun theDeviceMicStaysWhenItHeardYouAboutAsWell() {
        // device snr 14, phone snr 18: better, but not clearly (under 6 dB)
        val p = MicPick.pick(pass(Mic.DEVICE, -44f, -30f), pass(Mic.PHONE, -60f, -42f))
        assertEquals(Mic.DEVICE, p.mic); assertEquals(MicPick.Reason.DEVICE_USABLE, p.reason)
    }

    @Test fun thePhoneWinsOnlyWhenClearlyBetter() {
        val p = MicPick.pick(pass(Mic.DEVICE, -44f, -38f), pass(Mic.PHONE, -60f, -25f))  // 6 vs 35
        assertEquals(Mic.PHONE, p.mic); assertEquals(MicPick.Reason.PHONE_CLEARLY_BETTER, p.reason)
        // exactly at the margin counts, one dB under does not
        val edge = MicPick.pick(pass(Mic.DEVICE, -50f, -30f), pass(Mic.PHONE, -60f, -34f))   // 20 vs 26
        assertEquals(Mic.PHONE, edge.mic)
        val under = MicPick.pick(pass(Mic.DEVICE, -50f, -30f), pass(Mic.PHONE, -60f, -35f))  // 20 vs 25
        assertEquals(Mic.DEVICE, under.mic)
    }

    @Test fun aDeviceMicThatHeardNothingLosesToAPhoneThatDid() {
        val p = MicPick.pick(pass(Mic.DEVICE, -44f, null, 0, 0, null), pass(Mic.PHONE, -60f, -25f))
        assertEquals(Mic.PHONE, p.mic); assertEquals(MicPick.Reason.DEVICE_DEAF, p.reason)
    }

    @Test fun aPhoneThatHeardNothingLeavesTheDevice() {
        val p = MicPick.pick(pass(Mic.DEVICE, -44f, -30f), pass(Mic.PHONE, -60f, null, 0, 0, null))
        assertEquals(Mic.DEVICE, p.mic)
        assertEquals(Mic.DEVICE, MicPick.pick(pass(Mic.DEVICE, -44f, -30f), null).mic)
    }

    @Test fun phoneThatTriggeredWhereTheDeviceNeverDidWins() {
        val p = MicPick.pick(pass(Mic.DEVICE, -50f, -30f, detections = 0), pass(Mic.PHONE, -60f, -35f, detections = 3))
        assertEquals(Mic.PHONE, p.mic)
    }

    @Test fun neitherMicHearingAnythingChoosesNothing() {
        val p = MicPick.pick(pass(Mic.DEVICE, -44f, null, 0, 0, null), pass(Mic.PHONE, -60f, null, 0, 0, null))
        assertNull(p.mic); assertEquals(MicPick.Reason.NOTHING_HEARD, p.reason)
    }

    @Test fun theSpokenSummaryNamesTheMicAndTheGain() {
        val p = MicPick.pick(pass(Mic.DEVICE, -44f, -38f), pass(Mic.PHONE, -60f, -25f, gain = 4f))
        val s = MicPick.summary(p, "the car")
        assertTrue(s, s.contains("phone mic heard you clearly better than the mic of the car"))
        assertTrue(s, s.contains("Starting gain 4 decibels"))
        assertFalse(s.contains('—'))
        assertTrue(MicPick.summary(MicPick.pick(null, null), "x").contains("didn't hear anything on either mic"))
        assertTrue(MicPick.phoneStep("the car").contains("where you normally keep it with the car"))
    }

    // -- the talk-over thresholds that follow from the measurement --

    @Test fun noMeasurementKeepsTheOldConstants() {
        assertEquals(TalkOverTuning.DEFAULT, TalkOverTuning.forMeasured(null, null))
        assertEquals(-50f, TalkOverTuning.DEFAULT.noiseHighDb, 0f)
        assertEquals(-42f, TalkOverTuning.DEFAULT.minDb, 0f)
        assertEquals(18f, TalkOverTuning.DEFAULT.aboveFloorDb, 0f)
    }

    @Test fun aQuietCarMicIsNotNoisyByItself() {
        // 2026-11-05: the car mic's own floor was -44 dBFS, above the fixed -50 "noisy" line.
        val t = TalkOverTuning.forMeasured(-44f, -34f)
        assertTrue(t.noiseHighDb > -44f)
        assertTrue("its speech clears its own minimum", -34f >= t.minDb)
        assertTrue(t.aboveFloorDb in 8f..18f)
    }

    @Test fun aGoodPhoneMicKeepsTheFullMargin() {
        val t = TalkOverTuning.forMeasured(-65f, -15f)
        assertEquals(18f, t.aboveFloorDb, 0f)
        assertTrue(t.noiseHighDb in -60f..-35f)
        assertTrue(t.minDb in -55f..-30f)
    }

    @Test fun thresholdsStayInSaneBounds() {
        for (floor in listOf(-90f, -70f, -50f, -30f, -10f)) for (peak in listOf(null, -80f, -40f, -5f)) {
            val t = TalkOverTuning.forMeasured(floor, peak)
            assertTrue("$floor/$peak $t", t.noiseHighDb in -60f..-35f && t.minDb in -55f..-30f && t.aboveFloorDb in 8f..18f)
        }
    }

    @Test fun theGateAndTheNoiseLevelTakeThemPerArm() {
        // A fresh NoiseLevel per arm forgets "high"; a quiet-mic threshold keeps a -44 floor from reading as noise.
        val noisy = NoiseLevel(-50f)
        val quietMic = NoiseLevel(TalkOverTuning.forMeasured(-44f, -34f).noiseHighDb)
        var now = 1_000L
        repeat(60) { noisy.add(-44f, now); quietMic.add(-44f, now); now += 100 }
        assertTrue(noisy.high)
        assertFalse(quietMic.high)
        assertFalse("a new arm starts calm", NoiseLevel(-50f).high)
    }
}

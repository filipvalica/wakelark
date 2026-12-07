package app.wakelark.camera

import app.wakelark.settings.CueMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BurstCuesTest {
    @Test
    fun cueStyleDecidesTheLeadAndTheTones() {
        assertEquals(BurstCues.Steps(BurstCues.Lead.SPOKEN_PAN, startTone = true, doneTone = true), BurstCues.steps(CueMode.SPOKEN))
        assertEquals(BurstCues.Steps(BurstCues.Lead.NONE, startTone = true, doneTone = true), BurstCues.steps(CueMode.TONES))
        assertEquals(BurstCues.Steps(BurstCues.Lead.NONE, startTone = false, doneTone = false), BurstCues.steps(CueMode.OFF))
    }

    @Test
    fun theWindowOpensAfterTheLeadHasFinishedNotWhileItIsSpoken() {
        assertEquals(150L, BurstCues.windowOpensAfterMs(0L))
        assertEquals(950L, BurstCues.windowOpensAfterMs(800L))
        assertEquals(BurstCues.MAX_LEAD_MS + BurstCues.GAP_MS, BurstCues.windowOpensAfterMs(60_000L))
        assertEquals(150L, BurstCues.windowOpensAfterMs(-5L))
    }

    @Test
    fun aPanUsesTheWholeWindowAndAQuickLookMayEndEarly() {
        val pan = LookBurst.plan("look along the shelf")
        assertFalse(pan.config.endsWhenStill)
        assertEquals(4_000L, pan.config.windowMs)
        assertTrue(LookBurst.plan("which one is cheaper").config.endsWhenStill)
        val p = BurstPicker<String>(0, pan.config)
        p.offer(0, 120.0, LumaGrid(64, 48, IntArray(64 * 48) { it % 200 }), "a")
        assertFalse(p.done(3_900))   // a pan runs its whole window even when the phone is still
        assertTrue(p.done(4_000))
    }

    @Test
    fun alongTheShelfAloneIsAPanAsItWasHeardInCameraMode() {
        for (said in listOf("along the Shelf", "pan slowly", "look along the shelf", "go along the aisle")) {
            assertEquals(said, LookBurst.Mode.PAN, LookBurst.plan(said).mode)
        }
        assertEquals(LookBurst.Mode.QUICK, LookBurst.plan("what pan should i buy").mode)
    }

    @Test
    fun theNoPictureLineIsPlain() {
        assertFalse(BurstCues.NO_PICTURE.contains("—"))
        assertTrue(BurstCues.NO_PICTURE.endsWith("."))
    }
}

package app.wakelark.camera

import app.wakelark.camera.LabelPlacement.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LabelPlacementTest {
    private val vw = 400f
    private val vh = 600f
    private fun overlaps(a: R, b: R) = a.overlapArea(b) > 0f

    @Test
    fun theChipSitsAboveTheBoxEdgeNotOverIt() {
        val box = R(100f, 200f, 220f, 320f)
        val c = LabelPlacement.place(box, 80f, 24f, vw, vh, emptyList(), gap = 2f)
        assertEquals(box.t - 2f, c.b, 0.01f)
        assertFalse(overlaps(c, box))
        assertEquals(100f, c.l, 0.01f)
    }

    @Test
    fun atTheTopOfTheViewItGoesBelow() {
        val box = R(100f, 4f, 220f, 120f)
        val c = LabelPlacement.place(box, 80f, 24f, vw, vh, emptyList())
        assertEquals(box.b + 2f, c.t, 0.01f)
        assertFalse(overlaps(c, box))
    }

    @Test
    fun aBoxJustAboveBlocksThatSpotSoItMovesBelowOrSideways() {
        val me = R(100f, 200f, 220f, 320f)
        val above = R(90f, 150f, 240f, 196f)   // touches the space where the chip would go
        val c = LabelPlacement.place(me, 80f, 24f, vw, vh, listOf(above))
        assertFalse(overlaps(c, above))
        assertFalse(overlaps(c, me))
        assertEquals(me.b + 2f, c.t, 0.01f)
    }

    @Test
    fun chipsAlreadyPlacedAreAvoidedToo() {
        val a = R(100f, 200f, 220f, 320f)
        val b = R(110f, 330f, 230f, 450f)
        val chipA = LabelPlacement.place(a, 80f, 24f, vw, vh, listOf(b))
        val chipB = LabelPlacement.place(b, 80f, 24f, vw, vh, listOf(a, chipA))
        assertFalse(overlaps(chipA, chipB))
        assertFalse(overlaps(chipA, b))
        assertFalse(overlaps(chipB, a))
    }

    @Test
    fun theChipStaysInsideTheViewAtTheRightEdge() {
        val box = R(350f, 300f, 398f, 380f)
        val c = LabelPlacement.place(box, 120f, 24f, vw, vh, emptyList())
        assertTrue(c.l >= 0f && c.r <= vw && c.t >= 0f && c.b <= vh)
        assertFalse(overlaps(c, box))
    }

    @Test
    fun aBoxThatFillsTheViewTakesTheCornerInside() {
        val box = R(0f, 0f, vw, vh)
        val c = LabelPlacement.place(box, 80f, 24f, vw, vh, emptyList())
        assertEquals(0f, c.l, 0.01f)
        assertEquals(0f, c.t, 0.01f)
    }

    @Test
    fun whenEverySpotIsTakenTheLeastOverlapWins() {
        val box = R(100f, 200f, 220f, 320f)
        val wall = listOf(R(0f, 150f, 400f, 197f), R(0f, 323f, 400f, 380f), R(0f, 150f, 97f, 380f), R(223f, 150f, 400f, 380f))
        val c = LabelPlacement.place(box, 80f, 24f, vw, vh, wall)
        assertFalse(overlaps(c, box))
    }
}

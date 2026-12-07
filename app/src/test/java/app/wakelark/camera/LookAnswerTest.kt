package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LookAnswerTest {
    private val spec = """{"say": "The left one. It covers brown patch.", "speak": true,
        "boxes": [{"label": "pick", "box": [212, 140, 398, 610], "confidence": 0.8}],
        "arrow": {"from": [512, 700], "to": [305, 375]}, "request": null, "crop": null}"""

    @Test
    fun theSpecExampleParses() {
        val a = LookAnswer.parse(spec, 1024, 768)!!
        assertEquals("The left one. It covers brown patch.", a.say)
        assertEquals(Box(212f, 140f, 398f, 610f), a.boxes.single().box)
        assertEquals(LookArrow(512f, 700f, 305f, 375f), a.arrow)
        assertNull(a.request); assertNull(a.banner); assertNull(a.nextCrop); assertFalse(a.handOff)
        assertEquals("pick", a.boxes[0].shownLabel)
    }

    @Test
    fun noSayIsNoAnswer() {
        assertNull(LookAnswer.parse("""{"say": "  ", "boxes": []}""", 1024, 768))
        assertNull(LookAnswer.parse("not json", 1024, 768))
        assertNull(LookAnswer.parse("""{"boxes": []}""", 1024, 768))
    }

    @Test
    fun boxesAreCheckedAgainstTheFrame() {
        val json = """{"say": "x", "boxes": [
            {"label": "edge", "box": [1000, 10, 1040, 50], "confidence": 0.9},
            {"label": "outside", "box": [1200, 10, 1300, 50], "confidence": 0.9},
            {"label": "backwards", "box": [300, 300, 200, 400], "confidence": 0.9},
            {"label": "silly", "box": [1, 1, 5, 5], "confidence": 1.5},
            {"label": "short", "box": [1, 1, 5], "confidence": 0.5},
            {"label": "unsure", "box": [10, 10, 50, 50], "confidence": 0.3}]}"""
        val a = LookAnswer.parse(json, 1024, 768)!!
        assertEquals(listOf("edge", "unsure"), a.boxes.map { it.label })
        assertEquals(1024f, a.boxes[0].box.x2)          // 16 px past the edge: clamped, not dropped
        assertTrue(a.boxes[1].unsure)
        assertEquals("unsure?", a.boxes[1].shownLabel)
    }

    @Test
    fun atMostSixBoxes() {
        val one = """{"label": "a", "box": [1, 1, 9, 9], "confidence": 0.9}"""
        val a = LookAnswer.parse("""{"say": "x", "boxes": [${List(8) { one }.joinToString()}]}""", 100, 100)!!
        assertEquals(6, a.boxes.size)
    }

    @Test
    fun closerZoomsOnTheSurestBoxWhenNoCropIsGiven() {
        val json = """{"say": "Closer to the left one.", "request": "closer", "crop": null, "boxes": [
            {"label": "a", "box": [10, 10, 50, 50], "confidence": 0.4},
            {"label": "b", "box": [100, 100, 200, 200], "confidence": 0.7}]}"""
        val a = LookAnswer.parse(json, 1024, 768)!!
        assertEquals("Move closer", a.banner)
        assertEquals(Box(100f, 100f, 200f, 200f), a.nextCrop)
        val withCrop = LookAnswer.parse(json.replace("\"crop\": null", "\"crop\": [0, 0, 64, 48]"), 1024, 768)!!
        assertEquals(Box(0f, 0f, 64f, 48f), withCrop.nextCrop)
    }

    @Test
    fun unknownRequestIsIgnoredAndHandOffIsRecognised() {
        assertNull(LookAnswer.parse("""{"say": "x", "request": "zoom"}""", 10, 10)!!.request)
        assertTrue(LookAnswer.parse("""{"say": "x", "request": "ask_assistant"}""", 10, 10)!!.handOff)
        assertNull(LookAnswer.parse("""{"say": "x", "arrow": {"from": [1, 1], "to": [500, 1]}}""", 10, 10)!!.arrow)
    }

    /** Watch mode (phase 2): a glance with nothing to say is a valid, silent answer, but only there. */
    @Test
    fun aSilentWatchGlanceIsAnAnswerOnlyInWatchMode() {
        val quiet = """{"say": "", "speak": false, "boxes": [{"label": "x", "box": [1, 1, 5, 5], "confidence": 0.9}]}"""
        val a = LookAnswer.parse(quiet, 10, 10, watch = true)!!
        assertFalse(a.speak); assertTrue(a.boxes.isEmpty()); assertEquals("", a.say)
        assertNull(LookAnswer.parse(quiet, 10, 10))
        assertTrue(LookAnswer.parse("""{"say": "The vice is loose.", "speak": true}""", 10, 10, watch = true)!!.speak)
        assertNull(LookAnswer.parse("""{"say": "", "speak": true}""", 10, 10, watch = true))
    }

    @Test
    fun zoomToNamesTheTargetBoxAndIsDroppedOnAZoomedPicture() {
        val json = """{"say": "Zooming in.", "request": "zoom_to", "crop": [400, 300, 520, 360], "boxes": [
            {"label": "plate", "box": [10, 10, 50, 50], "confidence": 0.9}]}"""
        val a = LookAnswer.parse(json, 1024, 768)!!
        assertEquals("zoom_to", a.request)
        assertEquals(Box(400f, 300f, 520f, 360f), a.zoomBox)
        assertNull(a.nextCrop)
        assertNull(a.banner)
        val noCrop = LookAnswer.parse(json.replace("[400, 300, 520, 360]", "null"), 1024, 768)!!
        assertEquals(Box(10f, 10f, 50f, 50f), noCrop.zoomBox)
        val again = LookAnswer.parse(json, 1024, 768, zoomed = true)!!
        assertNull(again.request); assertNull(again.zoomBox); assertNull(again.crop)
        assertEquals("closer", LookAnswer.parse("""{"say": "x", "request": "closer"}""", 10, 10)!!.request)
        assertNull(LookAnswer.parse("""{"say": "x", "request": "closer"}""", 10, 10, zoomed = true)!!.request)
    }

    @Test
    fun rolesDefaultToOtherAndUnknownValuesBecomeOther() {
        val json = """{"say": "Take the grey can.", "boxes": [
            {"label": "grey can", "box": [10, 10, 100, 100], "confidence": 0.9, "role": "pick"},
            {"label": "red can", "box": [110, 10, 200, 100], "confidence": 0.9, "role": "AVOID"},
            {"label": "x", "box": [210, 10, 300, 100], "confidence": 0.9, "role": "best"},
            {"label": "y", "box": [310, 10, 400, 100], "confidence": 0.9, "role": null},
            {"label": "z", "box": [410, 10, 500, 100], "confidence": 0.9}]}"""
        val a = LookAnswer.parse(json, 1024, 768)!!
        assertEquals(listOf(BoxRole.PICK, BoxRole.AVOID, BoxRole.OTHER, BoxRole.OTHER, BoxRole.OTHER), a.boxes.map { it.role })
        assertEquals(listOf(1, 1, 1, 1, 1), a.boxes.map { it.frame })
        assertEquals(BoxRole.OTHER, BoxRole.of(null))
    }

    @Test
    fun detailIsKeptForTheChatAndNeverPartOfSay() {
        val a = LookAnswer.parse("""{"say": "Take the grey can.", "detail": "  Shake it for a minute.  "}""", 10, 10)!!
        assertEquals("Take the grey can.", a.say)
        assertEquals("Shake it for a minute.", a.detail)
        assertEquals("Take the grey can.\n\nShake it for a minute.", a.chatText)
        val plain = LookAnswer.parse("""{"say": "Take the grey can.", "detail": null}""", 10, 10)!!
        assertEquals("", plain.detail)
        assertEquals("Take the grey can.", plain.chatText)
        assertEquals(LookAnswer.DETAIL_MAX, LookAnswer.parse("""{"say": "x", "detail": "${"d".repeat(900)}"}""", 10, 10)!!.detail.length)
    }

    @Test
    fun burstFramesAreHeldInsideTheFramesSentAndTheAnswerOpensOnThePick() {
        val json = """{"say": "The grey can, second picture.", "boxes": [
            {"label": "a", "box": [10, 10, 100, 100], "confidence": 0.9, "role": "other", "frame": 1},
            {"label": "b", "box": [10, 10, 100, 100], "confidence": 0.7, "role": "pick", "frame": 3},
            {"label": "c", "box": [10, 10, 100, 100], "confidence": 0.7, "frame": 9},
            {"label": "d", "box": [10, 10, 100, 100], "confidence": 0.7, "frame": 0}], "request": "zoom_to", "crop": [0, 0, 50, 50]}"""
        val a = LookAnswer.parse(json, 1024, 768, frames = 3)!!
        assertEquals(listOf(1, 3, 3, 1), a.boxes.map { it.frame })
        assertEquals(3, a.frameToShow)
        assertEquals(3, a.frames)
        assertNull(a.request)   // a pan has no single view to zoom
        assertNull(a.crop)
        // One picture: every frame is 1 whatever the model wrote.
        assertEquals(listOf(1, 1, 1, 1), LookAnswer.parse(json, 1024, 768)!!.boxes.map { it.frame })
        // No pick: the surest box's picture; no boxes: the first.
        val noPick = a.boxes.map { it.copy(role = BoxRole.OTHER) }
        assertEquals(1, LookAnswer.frameToShow(noPick, 3))
        assertEquals(3, LookAnswer.frameToShow(noPick.drop(1), 3))
        assertEquals(1, LookAnswer.frameToShow(emptyList(), 3))
    }

    @Test
    fun boxStyleSeparatesPickAvoidAndOther() {
        assertEquals(BoxStyle.GREEN, BoxStyle.colour(BoxRole.PICK))
        assertEquals(BoxStyle.RED, BoxStyle.colour(BoxRole.AVOID))
        assertEquals(BoxStyle.AMBER, BoxStyle.colour(BoxRole.OTHER))
        assertEquals(3, setOf(BoxStyle.GREEN, BoxStyle.RED, BoxStyle.AMBER).size)
        assertEquals("\u2713 grey can", BoxStyle.chipLabel("grey can", BoxRole.PICK))
        assertEquals("\u2715 red can?", BoxStyle.chipLabel("red can?", BoxRole.AVOID))
        assertEquals("\u2713", BoxStyle.chipLabel("", BoxRole.PICK))
        assertEquals("shelf", BoxStyle.chipLabel("shelf", BoxRole.OTHER))
        assertNotEquals(BoxStyle.chipTextColour(BoxRole.AVOID), BoxStyle.chipTextColour(BoxRole.PICK))
    }

    @Test
    fun theNextStepIsTrimmedCappedSaidAndShown() {
        val a = LookAnswer.parse(spec.replace("\"request\"", "\"next\": \"  Now the second shelf.  \", \"request\""), 1024, 768)!!
        assertEquals("Now the second shelf.", a.next)
        assertEquals("The left one. It covers brown patch. Now the second shelf.", a.spokenText)
        assertEquals("${a.spokenText}\n\nmore", a.copy(detail = "more").chatText)
        val long = LookAnswer.parse(spec.replace("\"request\"", "\"next\": \"${"x".repeat(300)}\", \"request\""), 1024, 768)!!
        assertEquals(LookAnswer.NEXT_MAX, long.next.length)
        // an answer without it, or with null: as before
        assertEquals("", LookAnswer.parse(spec, 1024, 768)!!.next)
        assertEquals("", LookAnswer.parse(spec.replace("\"request\"", "\"next\": null, \"request\""), 1024, 768)!!.next)
        assertEquals("The left one. It covers brown patch.", LookAnswer.parse(spec, 1024, 768)!!.spokenText)
    }
}

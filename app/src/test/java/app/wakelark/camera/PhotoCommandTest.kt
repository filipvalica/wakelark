package app.wakelark.camera

import app.wakelark.camera.PhotoCommand.Look
import app.wakelark.camera.PhotoCommand.Take
import app.wakelark.media.MediaCommand
import app.wakelark.timers.TimerCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoCommandTest {
    private fun p(s: String) = PhotoCommand.parse(s)

    @Test
    fun take() {
        assertEquals(Take, p("take a photo"))
        assertEquals(Take, p("Hey Isaac, take a picture."))
        assertEquals(Take, p("snap a pic"))
        assertEquals(Take, p("take a photo of the road"))
        assertEquals(Take, p("take another photo please"))
    }

    @Test
    fun look() {
        assertEquals(Look(null), p("take a look at this"))
        assertEquals(Look(null), p("look at this"))
        assertEquals(Look("is this outlet wired right"), p("Take a look at this, is this outlet wired right?"))
        assertEquals(Look("what kind of bolt is it"), p("look at this what kind of bolt is it"))
        assertEquals(Look(null), p("what am I looking at"))
        assertEquals(Look("what this is"), p("take a picture and tell me what this is"))
        assertEquals(Look(null), p("check this out"))
    }

    /**
     * 2026-10-28 20:29-20:31: these reached the assistant, which said to take the photo by
     * hand. Each row is what was said (names and the store removed) and what the phone must do.
     */
    @Test
    fun phrasingsFromTheFieldReachThePhone() {
        val rows = listOf(
            "take a picture of this piece" to Look(null),
            "can you take a picture of this and tell me which one to get" to Look("which one to get"),
            "take a photo and look at it" to Look(null),
            "take a photo and look at it, is this the right one" to Look("is this the right one"),
            "snap a photo of this label" to Look(null),
            "snap a shot of that" to Look(null),
            "take a snapshot of my tire" to Take,
            "grab a pic of the receipt please" to Take,
            "take another one" to Take,
            "take another" to Take,
            "take a photo of this and tell me what it says" to Look("what it says"),
            "take a picture of that bottle and read me the label" to Look("read me the label"),
            "take a pic and let me know if it's blurry" to Look("if it's blurry"),
            "take a photo and then tell me what this is" to Look("what this is"),
            // The phrases the assistant is told to send back as [[do: ...]].
            "take a photo" to Take,
            "take a look at this, which one is the fungicide" to Look("which one is the fungicide"),
        )
        for ((said, want) in rows) assertEquals(said, want, p(said))
    }

    @Test
    fun everythingElseIsForTheAssistant() {
        val rows = listOf(
            "take a look at the weather tomorrow",
            "look at my calendar",
            "how do I take a good photo of the moon",
            "take a photo of the moon with a long exposure and then tell me about astrophotography",
            "photo",
            // 2026-10-28 20:29:31: a complaint that mentions a photo is not a command.
            "yeah this is a perfect example of the split again between the app and you I just asked you to take a photo and look at it let me just take it manually and then I'll send it to you",
            "I just asked you to take a photo",
            "the photo was blurry",
            "did you take the photo",
            "send me the photo",
            "I'll take a picture later",
            "that picture is upside down",
            "take another look at the schedule",
            "take another route home",
            "get a shot and tell me if it hurts",
            "take the shot and tell me if it went in",
            "what do you see in the photo I sent",
        )
        for (said in rows) assertNull(said, p(said))
        // Other parsers do not take photo phrases.
        assertNull(MediaCommand.parse("take a photo"))
        assertNull(TimerCommand.parse("take a look at this"))
    }

    @Test
    fun pointingAtSomethingWaitsForTheQuestion() {
        assertTrue(PhotoCommand.isCompleteAsSaid("take a photo"))
        assertTrue(PhotoCommand.isCompleteAsSaid("take a photo of the road"))
        assertTrue(PhotoCommand.isCompleteAsSaid("take another one"))
        // 2026-10-28 20:31:25: a question may follow "of this piece" after a breath.
        assertFalse(PhotoCommand.isCompleteAsSaid("take a picture of this piece"))
        assertFalse(PhotoCommand.isCompleteAsSaid("take a look at this"))
        assertFalse(PhotoCommand.isCompleteAsSaid("the photo was blurry"))
    }

    /** 2026-10-29 drive: "hey take a look at this" has a "hey" with no name and fell to the assistant. */
    @Test
    fun discourseMarkersBeforeTheCommand() {
        assertEquals(Look(null), p("hey take a look at this"))
        assertEquals(Take, p("okay isaac take a photo"))
        assertEquals(Take, p("hey take a picture"))
        assertEquals(Take, p("so take a photo"))
        assertEquals(Take, p("actually can you take a picture"))
        assertEquals(Take, p("alright hey isaac please take a photo"))
        assertEquals(Look("what is this"), p("hey look at this what is this"))
        assertNull(p("hey"))
    }

    @Test
    fun anyOtherOpeningClauseStaysWithTheAssistant() {
        assertNull(p("I just asked you to take a photo"))
        assertNull(p("actually let's start with the camera test can you take a picture of this"))
        assertNull(p("why did you take a photo"))
        assertNull(p("you should take a picture of that"))
    }

    /** Owner 2026-10-30: far targets are found, zoomed on and read by the phone. */
    @Test
    fun farTargetsAreZoomedOn() {
        for (t in listOf("take a picture of that license plate", "Take a picture of that bulletin board.", "hey Isaac, take a photo of that sign please",
                "what does that sign say", "what does that street sign say", "read that sign", "read me the menu board", "what's on that billboard",
                "what is written on the sign", "snap a picture of those prices")) {
            val c = PhotoCommand.parse(t)
            assertTrue(t, c is PhotoCommand.Look && c.target)
            assertTrue(t, PhotoCommand.isCompleteAsSaid(t))
        }
    }

    /** v45 review 6: messages and screens are not camera targets. */
    @Test
    fun textsNumbersAndScreensStayOffTheCamera() {
        for (t in listOf("what does the text say", "read the text", "read me the text", "read my texts", "what's the number", "read the number",
                "what does the address say", "what does that screen say", "what's on the screen", "what does the display say", "read the price",
                "what does the board say", "what does the notice say", "read the label")) {
            val c = PhotoCommand.parse(t)
            assertFalse(t, c is PhotoCommand.Look && c.target)
        }
        for (t in listOf("what does the board over there say", "read the notice ahead", "read that label", "what does that notice say",
                "read the sign", "what does the sign say", "read that plate", "take a picture of that text")) {
            val c = PhotoCommand.parse(t)
            assertTrue(t, c is PhotoCommand.Look && c.target)
        }
    }

    @Test
    fun nearOrVagueTargetsKeepTheOldRoute() {
        for (t in listOf("what does the manual say", "what does that guy say", "read that message", "what does the weather say",
                "take a picture of that one", "take a picture of that thing", "what does that sign say about parking and then call mom")) {
            val c = PhotoCommand.parse(t)
            assertTrue(t, c == null || (c is PhotoCommand.Look && !c.target))
        }
    }
}

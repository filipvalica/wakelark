package app.wakelark.screenshot

import app.wakelark.commands.CommandClaim
import app.wakelark.commands.PhoneCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotCommandTest {
    private fun q(s: String) = ScreenshotCommand.parse(s)

    @Test
    fun bareScreenshotPhrasesAreCompleteAsSaid() {
        for (s in listOf(
            "Take a screenshot", "take a screenshot please", "Hey take a screenshot", "can you take a screenshot", "grab a screenshot",
            "take a screenshot of this", "take a screenshot of my screen", "Screenshot this", "screenshot", "screenshot that please",
            "take a screen shot", "take a screen capture", "capture the screen shot", "take another screenshot", "okay Isaac take a screenshot now",
        )) {
            val c = q(s)
            assertEquals(s, ScreenshotCommand(null, bare = true), c)
            assertTrue(s, ScreenshotCommand.isCompleteAsSaid(s))
        }
    }

    @Test
    fun lookAtMyScreenWaitsForAQuestion() {
        for (s in listOf("look at my screen", "Look at my screen.", "what's on my screen", "What is on my screen?", "what's on the screen right now",
            "read my screen", "read the screen", "can you see my screen", "could you look at my screen", "check my phone screen", "what do you see on my screen")) {
            assertEquals(s, ScreenshotCommand(null, bare = false), q(s))
            assertFalse(s, ScreenshotCommand.isCompleteAsSaid(s))
        }
    }

    @Test
    fun aQuestionAfterTheCommandIsKept() {
        assertEquals("what this error means", q("take a screenshot and tell me what this error means")?.question)
        assertEquals("which button to press", q("look at my screen and tell me which button to press")?.question)
        assertEquals("what is the total", q("take a screenshot of this and then what is the total")?.question)
        assertEquals("what to tap next", q("look at my screen and tell me what to tap next")?.question)
        assertFalse(q("take a screenshot and tell me what this error means")!!.bare)
    }

    @Test
    fun otherSentencesAreLeftToTheAssistant() {
        for (s in listOf(
            "my screen is cracked what should i do", "look at the screen size of the new pixel", "what's the best screen protector",
            "take a look at this", "take a photo", "take a picture of this", "I just asked you to take a screenshot", "why can't you take a screenshot",
            "how do i take a screenshot on a pixel", "screenshots are annoying", "turn off my screen", "what's on tv", "read my last text", "",
            "take a look at my screen time", "look at my screen time report",
        )) assertNull(s, q(s))
    }

    @Test
    fun messageAlwaysSaysItIsAScreenshot() {
        assertEquals("Here is a screenshot of my screen.", ScreenshotCommand(null, true).message())
        assertEquals("Here is a screenshot of my screen. what does this say", ScreenshotCommand("what does this say", false).message())
    }

    @Test
    fun routedBeforePhotosAndBehindItsSwitch() {
        val on: (PhoneCommand) -> Boolean = { true }
        assertEquals(PhoneCommand.SCREENSHOT, CommandClaim.of("take a screenshot", on)?.command)
        assertEquals(PhoneCommand.SCREENSHOT, CommandClaim.of("look at my screen", on)?.command)
        assertEquals(PhoneCommand.PHOTO, CommandClaim.of("take a photo", on)?.command)
        assertEquals(PhoneCommand.PHOTO, CommandClaim.of("take a look at this", on)?.command)
        val off = CommandClaim.switches(setOf(PhoneCommand.SCREENSHOT), directive = false)
        assertNull(CommandClaim.of("take a screenshot", off))
        // The assistant's own [[do: look at my screen]] obeys this switch (v45 review 7), and passes it when on.
        assertNull(CommandClaim.of("look at my screen", CommandClaim.switches(setOf(PhoneCommand.SCREENSHOT), directive = true)))
        assertEquals(PhoneCommand.SCREENSHOT, CommandClaim.of("look at my screen", CommandClaim.switches(emptySet(), directive = true))?.command)
    }

    @Test
    fun examplesOfTheCommandAreCaught() {
        for (ex in PhoneCommand.SCREENSHOT.examples) assertTrue(ex, q(ex) != null)
    }
}

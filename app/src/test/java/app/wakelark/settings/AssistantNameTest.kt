package app.wakelark.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AssistantNameTest {
    private val app = "Wakelark"

    @Test
    fun cleanTrimsAndKeepsCasing() {
        assertEquals("Max", AssistantName.clean("  Max "))
        assertEquals("Doctor Sam", AssistantName.clean("Doctor   Sam"))
        assertEquals("O'Brien", AssistantName.clean("O’Brien"))
        assertEquals("Zoë", AssistantName.clean("Zoë"))
        assertEquals("Captain Kit Kat", AssistantName.clean("Captain Kit Kat"))
    }

    @Test
    fun cleanRejectsWhatIsNotAName() {
        assertNull(AssistantName.clean(""))
        assertNull(AssistantName.clean("   "))
        assertNull(AssistantName.clean("R2D2"))
        assertNull(AssistantName.clean("Ann-Marie"))
        assertNull(AssistantName.clean("Max!"))
        assertNull(AssistantName.clean("one two three four"))
        assertNull(AssistantName.clean("'"))
        assertNull(AssistantName.clean("Sam'"))
        assertNull(AssistantName.clean("'Sam"))
        assertNull(AssistantName.clean("A".repeat(AssistantName.MAX_LENGTH + 1)))
    }

    @Test
    fun theDefaultChangesNothing() {
        val s = "Say \"Hey Isaac\" while Isaac is talking. Allow it for Wakelark."
        assertEquals(s, AssistantName.personalize(s, "Isaac", app))
        assertEquals("hey isaac set a timer", AssistantName.forParsing("hey isaac set a timer", "Isaac"))
        // The v37 pattern, character for character.
        assertEquals("^\\s*(?:(?:listening|listen)[.,!]?\\s*)?(?:(?:hey|hi|a)[,\\s]+isaac[.,!?]?\\s*)*",
            AssistantName.leadingEcho("Isaac").pattern)
    }

    @Test
    fun personalizeLeavesTheAppNameAlone() {
        assertEquals("Say \"Hey Max\" while Max is talking. Allow it for Wakelark.",
            AssistantName.personalize("Say \"Hey Isaac\" while Isaac is talking. Allow it for Wakelark.", "Max", app))
        assertEquals("Max’s replies", AssistantName.personalize("Isaac’s replies", "Max", app))
        assertEquals("Isaacson stays", AssistantName.personalize("Isaacson stays", "Max", app))
    }

    @Test
    fun leadingEchoStripsTheNewName() {
        val re = AssistantName.leadingEcho("Doctor Sam")
        assertEquals("what time is it", "Listening. hey doctor sam, Hey Doctor Sam what time is it".replace(re, ""))
        assertEquals("hey isaac what time is it", "hey isaac what time is it".replace(re, ""))
        assertEquals("what time is it", "hi Max what time is it".replace(AssistantName.leadingEcho("Max"), ""))
        assertEquals("Maxine is here", "Maxine is here".replace(AssistantName.leadingEcho("Max"), ""))
    }

    @Test
    fun forParsingTurnsTheAddressIntoTheDefaultName() {
        assertEquals("isaac set a timer for 5 minutes", AssistantName.forParsing("Max set a timer for 5 minutes", "Max"))
        assertEquals("thanks isaac", AssistantName.forParsing("thanks Max", "Max"))
        assertEquals("stop the stopwatch please isaac.", AssistantName.forParsing("stop the stopwatch please doctor sam.", "Doctor Sam"))
        assertEquals("tell Maxine hello", AssistantName.forParsing("tell Maxine hello", "Max"))
        assertEquals("is Max coming", AssistantName.forParsing("is Max coming", "Max"))
    }

    @Test
    fun wakePhraseFollowsTheNameUnlessTheUserTypedOne() {
        assertEquals("Hey Max", AssistantName.phraseAfterRename("Hey Isaac", "Isaac", "Max"))
        assertEquals("Hey Max", AssistantName.phraseAfterRename("hey isaac", "Isaac", "Max"))
        assertEquals("Hey Max", AssistantName.phraseAfterRename("", "Isaac", "Max"))
        assertEquals("Hey Nova", AssistantName.phraseAfterRename("Hey Max", "Max", "Nova"))
        assertEquals("OK computer", AssistantName.phraseAfterRename("OK computer", "Isaac", "Max"))
    }

    /** A name made of a command word broke that command (review 2026-10-29: "cancel the timer" with the name Timer). */
    @Test
    fun commandWordsAreNotNames() {
        for (w in listOf("Pause", "play", "Stop", "Skip", "Next", "Timer", "Stopwatch", "Lap", "Cancel", "Photo", "Picture",
                "Yes", "No", "Over", "Camera", "Look", "Back")) {
            assertNull(w, AssistantName.clean(w))
            assertEquals(w, w, AssistantName.commandWord(w))
        }
        assertNull(AssistantName.clean("Captain Stop"))
        assertEquals("Stop", AssistantName.commandWord("Captain Stop"))
        // Whole words only, and a name that is not one at all has no command word to report.
        assertEquals("Nova", AssistantName.clean("Nova"))
        assertEquals("Skipper", AssistantName.clean("Skipper"))
        assertEquals("Lookout", AssistantName.clean("Lookout"))
        assertNull(AssistantName.commandWord("Max"))
        assertNull(AssistantName.commandWord("R2D2"))
        assertEquals("Isaac", AssistantName.clean("Isaac"))
    }

    /** Parsers that take words out of the sentence get only the leading name swapped. */
    @Test
    fun leadingOnlySwapKeepsTheTail() {
        assertEquals("hey isaac text Sam saying thanks Max", AssistantName.forParsing("hey Max text Sam saying thanks Max", "Max", trailing = false))
        assertEquals("call Max", AssistantName.forParsing("call Max", "Max", trailing = false))
        assertEquals("call isaac", AssistantName.forParsing("call Max", "Max"))
        assertEquals("hey isaac call Max", AssistantName.forParsing("hey isaac call Max", "Isaac", trailing = false))
    }
}

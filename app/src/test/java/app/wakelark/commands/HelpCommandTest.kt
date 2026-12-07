package app.wakelark.commands

import org.junit.Assert.assertEquals
import org.junit.Test

class HelpCommandTest {
    @Test
    fun asksForTheList() {
        for (s in listOf(
            "What can I say?", "what can you do", "Hey Isaac, what can I say", "help", "Help me", "list commands",
            "show me the commands", "what are the commands", "what are your voice commands", "what can I ask you",
            "what else can you do", "ok what can I say here", "what commands do you know", "tell me the phone commands please",
        )) assertEquals(s, true, HelpCommand.matches(s))
    }

    @Test
    fun ordinarySentencesStayWithTheAssistant() {
        for (s in listOf(
            "can you help me with the gutters", "help me pick one", "what can I say to my landlord about the rent",
            "what can you do about the noise", "I need help with the recipe", "what did you say",
            "help me write an email", "what can I do with leftover rice", "list the ingredients", "show me the photos",
            // Follow-ups and a possible real call for help (2026-10-29 review).
            "what are my options", "what are the options", "what do you do", "I need help", "what do you do about the noise",
            "",
        )) assertEquals(s, false, HelpCommand.matches(s))
    }

    @Test
    fun bareHelpOnlyStartsAConversation() {
        for (s in listOf("help", "Help me", "ok help please")) {
            assertEquals(s, true, HelpCommand.matches(s, startsConversation = true))
            assertEquals(s, false, HelpCommand.matches(s, startsConversation = false))
        }
        // The longer phrasings are still caught inside a follow-up window.
        assertEquals(true, HelpCommand.matches("what can I say", startsConversation = false))
    }

    @Test
    fun howDoIUseThisInCameraModeIsALookQuestion() {
        assertEquals(true, HelpCommand.matches("how do i use this"))
        assertEquals(false, HelpCommand.matches("how do i use this", cameraActive = true))
        assertEquals(true, HelpCommand.matches("how do i use the app", cameraActive = true))
    }
}

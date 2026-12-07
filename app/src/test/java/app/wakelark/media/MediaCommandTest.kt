package app.wakelark.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCommandTest {
    private fun p(s: String) = MediaCommand.parse(s)

    @Test
    fun commands() {
        assertEquals(MediaCommand.PAUSE, p("pause"))
        assertEquals(MediaCommand.PAUSE, p("Pause."))
        assertEquals(MediaCommand.PAUSE, p("pause media"))
        assertEquals(MediaCommand.PAUSE, p("pause the book please"))
        assertEquals(MediaCommand.PAUSE, p("Hey Isaac, pause"))
        assertEquals(MediaCommand.PAUSE, p("stop the music"))
        assertEquals(MediaCommand.PAUSE, p("stop playing music"))
        assertEquals(MediaCommand.PAUSE, p("stop playing"))
        assertEquals(MediaCommand.PLAY, p("play media"))
        assertEquals(MediaCommand.PLAY, p("resume"))
        assertEquals(MediaCommand.PLAY, p("play"))
        assertEquals(MediaCommand.NEXT, p("skip track"))
        assertEquals(MediaCommand.NEXT, p("next song"))
        assertEquals(MediaCommand.NEXT, p("skip"))
        assertEquals(MediaCommand.PREVIOUS, p("previous track"))
        assertEquals(MediaCommand.REWIND, p("go back 30 seconds"))
        assertEquals(MediaCommand.REWIND, p("rewind"))
        assertEquals(MediaCommand.FORWARD, p("skip ahead"))
        assertEquals(MediaCommand.STOP_LISTENING, p("cancel"))
        assertEquals(MediaCommand.STOP_LISTENING, p("Isaac, cancel"))
        assertEquals(MediaCommand.STOP_LISTENING, p("stop listening"))
        assertEquals(MediaCommand.STOP_LISTENING, p("that's all"))
    }

    @Test
    fun endPhrasesCloseTheConversation() {
        for (s in listOf("I'm done", "I am done", "Forget it", "Goodbye", "good bye", "Isaac, goodbye", "never mind", "forget it please"))
            assertEquals(s, MediaCommand.STOP_LISTENING, p(s))
    }

    @Test
    fun bareThanksClosesOnlyInsideAFollowUp() {
        assertNull(p("thanks"))
        assertNull(p("thank you"))
        assertNull(MediaCommand.parse("thanks", closesOnThanks = false))
        for (s in listOf("thanks", "Thank you.", "thanks a lot", "thank you very much"))
            assertEquals(s, MediaCommand.STOP_LISTENING, MediaCommand.parse(s, closesOnThanks = true))
        // A thank-you with a request after it is still a request.
        assertNull(MediaCommand.parse("thanks can you set a timer", closesOnThanks = true))
        assertNull(MediaCommand.parse("thank you for the directions", closesOnThanks = true))
    }

    @Test
    fun endPhrasesAreWholeUtterancesOnly() {
        assertTrue(MediaCommand.isEndPhrase("I'm done"))
        assertTrue(MediaCommand.isEndPhrase("goodbye"))
        assertTrue(MediaCommand.isEndPhrase("Hey Isaac, forget it"))
        assertFalse(MediaCommand.isEndPhrase("I'm done with the first coat, what next"))
        assertFalse(MediaCommand.isEndPhrase("thanks"))
        assertFalse(MediaCommand.isEndPhrase("cancel"))
        assertFalse(MediaCommand.isEndPhrase(""))
    }

    @Test
    fun sentencesAreForTheAssistant() {
        assertNull(p("I'm done with the first coat of paint"))
        assertNull(p("say goodbye to my mother"))
        assertNull(p("pause the timer when the caulk sets"))
        assertNull(p("play me something by the Beatles from the sixties"))
        assertNull(p("what's next"))
        assertNull(p("next step"))
        assertNull(p("stop"))
        assertNull(p("continue"))
        assertNull(p("skip the third step and go to the fourth"))
        assertNull(p("go back to step two"))
        assertNull(p(""))
    }
}

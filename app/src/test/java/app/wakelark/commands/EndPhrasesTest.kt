package app.wakelark.commands

import app.wakelark.media.MediaCommand
import app.wakelark.service.KeepListening
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndPhrasesTest {
    @Test
    fun everyListedPhraseEndsAConversationInBothPlaces() {
        for (p in EndPhrases.PHRASES) {
            assertTrue("KeepListening: $p", KeepListening.isEnd(p))
            assertEquals("MediaCommand: $p", MediaCommand.STOP_LISTENING, MediaCommand.parse(p))
        }
    }

    @Test
    fun apostropheIsOptionalAndPunctuationIgnored() {
        assertTrue(KeepListening.isEnd("Thats all."))
        assertEquals(MediaCommand.STOP_LISTENING, MediaCommand.parse("That's it!"))
    }

    @Test
    fun inFlowsPhrasesAreASubsetOfTheOneList() {
        assertTrue(EndPhrases.PHRASES.containsAll(EndPhrases.IN_FLOWS))
        assertFalse(MediaCommand.isEndPhrase("that's all"))
    }

    @Test
    fun ordinarySentencesAreNotEnds() {
        assertFalse(KeepListening.isEnd("that's all the sizes they have in stock today"))
        assertEquals(null, MediaCommand.parse("tell me what else is nothing else"))
    }
}

class FalseWakeDismissalTest {
    @Test
    fun bareNeverMindPhrasesDismiss() {
        for (p in listOf("never mind", "Nevermind.", "never mind that", "Forget it!")) assertTrue(p, EndPhrases.isFalseWakeDismissal(p))
    }

    @Test
    fun cancelAndLongerSentencesDoNot() {
        for (p in listOf("cancel", "never mind the timer", "never mind what time is it", "that's all", "")) assertFalse(p, EndPhrases.isFalseWakeDismissal(p))
    }
}

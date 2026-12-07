package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeepListeningTest {
    @Test fun windowTable() {
        assertEquals(15_000L, KeepListening.windowMs(false, 8, 15_000L))
        assertEquals(8_000L, KeepListening.windowMs(true, 8, 15_000L))
        assertEquals(3_000L, KeepListening.windowMs(true, 1, 15_000L))
        assertEquals(20_000L, KeepListening.windowMs(true, 90, 15_000L))
    }

    @Test fun reopenAfterAction() {
        assertTrue(KeepListening.reopenAfterAction(on = true, voiceMode = true))
        assertFalse(KeepListening.reopenAfterAction(on = false, voiceMode = true))
        assertFalse(KeepListening.reopenAfterAction(on = true, voiceMode = false))
    }

    @Test fun endPhrases() {
        for (s in listOf("That's all", "thanks, that's it", "Thank you, that's all.", "stop listening", "okay that's all for now", "that's it thanks",
            "we're done", "I'm done", "go to sleep", "nothing else", "ok thanks that'll be all")) assertTrue(s, KeepListening.isEnd(s))
        for (s in listOf("", "that's it, I'm going to the store and then", "what's all this", "set a timer for ten minutes", "thanks", "yes")) assertFalse(s, KeepListening.isEnd(s))
    }

    @Test fun endPhrasesWithLeadingFillers() {
        for (s in listOf("but that's all", "so that's it", "yeah that's all thanks", "okay so that's all", "and that's it for now", "no stop listening",
            "well that'll be all", "yeah okay that's all for now thanks")) assertTrue(s, KeepListening.isEnd(s))
        for (s in listOf("but what's all this", "so that's it, I'm going to the store and then", "and set a timer", "yeah")) assertFalse(s, KeepListening.isEnd(s))
    }

    @Test fun endPhraseClosesAnyFollowUpWindowWhateverTheSetting() {
        // v51 16:57: "but that's all" went to the model with the mode off and the mic reopened.
        assertTrue(KeepListening.closesWindow(inFollowUp = true, directive = false, utterance = "but that's all"))
        assertFalse(KeepListening.closesWindow(inFollowUp = false, directive = false, utterance = "that's all"))
        assertFalse(KeepListening.closesWindow(inFollowUp = true, directive = true, utterance = "that's all"))
        assertFalse(KeepListening.closesWindow(inFollowUp = true, directive = false, utterance = "what time is it"))
    }

    @Test fun theStopIsSaidAndHasNoEmDash() {
        assertEquals("Okay, I'll stop listening.", KeepListening.END_LINE)
        assertFalse(KeepListening.END_LINE.contains('\u2014'))
    }
}

class FalseWakeFirstWordsTest {
    @Test fun aBareNeverMindRightAfterAWakeIsDismissedWithKeepListeningOnOrOff() {
        assertTrue(KeepListening.dismissesFalseWake(firstAfterWake = true, directive = false, utterance = "never mind"))
        assertTrue(KeepListening.dismissesFalseWake(firstAfterWake = true, directive = false, utterance = "Forget it."))
    }

    @Test fun laterInTheConversationOrFromTheAssistantItStaysAClose() {
        assertFalse(KeepListening.dismissesFalseWake(firstAfterWake = false, directive = false, utterance = "never mind"))
        assertFalse(KeepListening.dismissesFalseWake(firstAfterWake = true, directive = true, utterance = "never mind"))
        assertFalse(KeepListening.dismissesFalseWake(firstAfterWake = true, directive = false, utterance = "that's all"))
        assertTrue(KeepListening.closesWindow(inFollowUp = true, directive = false, utterance = "never mind"))
    }
}

class ReopenAfterReplyTest {
    @Test fun offEndsAPlainReplyButKeepsTheMicForAQuestion() {
        assertFalse(KeepListening.reopenAfterReply(on = false, lastLine = "Opening Cues."))
        assertFalse(KeepListening.reopenAfterReply(on = false, lastLine = "It's 72 degrees and sunny."))
        assertTrue(KeepListening.reopenAfterReply(on = false, lastLine = "Which alarm, 6 or 7?"))
        assertTrue(KeepListening.reopenAfterReply(on = false, lastLine = "Do you want me to \"read it\"? "))
        assertTrue(KeepListening.reopenAfterReply(on = true, lastLine = "Opening Cues."))
    }
}

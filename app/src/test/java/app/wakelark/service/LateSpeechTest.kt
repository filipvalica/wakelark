package app.wakelark.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LateSpeechTest {
    @Test fun lateSpeechReopensTheMicOnlyInsideAConversation() {
        assertTrue(LateSpeech.mayReopenMic(true))
        assertFalse(LateSpeech.mayReopenMic(false))
    }
}

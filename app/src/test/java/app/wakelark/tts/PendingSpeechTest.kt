package app.wakelark.tts

import app.wakelark.service.sliceAfter
import app.wakelark.service.sliceBefore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PendingSpeechTest {
    @Test fun sentencesBeforeInitKeepTheirOrder() {
        var p: String? = null
        for (s in listOf("One.", "Two.", "Three.")) p = joinPending(p, s)
        assertEquals("One. Two. Three.", p)
    }

    @Test fun theFirstSentenceStartsTheText() = assertEquals("Hi.", joinPending(null, "Hi."))

    @Test fun speakQueuedAppendsInsteadOfOverwriting() {
        val src = File("src/main/java/app/wakelark/tts/AndroidTtsEngine.kt").readText()
        val body = src.sliceAfter("fun speakQueued(text: String) {").sliceBefore("val mode = currentMode()")
        assertTrue(body.contains("joinPending(pendingSpeakText, text)"))
        assertTrue(!body.contains("speak(text)"))
    }
}

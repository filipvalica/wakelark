package app.wakelark.stt

import org.junit.Assert.assertEquals
import org.junit.Test

class RecognizerNameTest {
    @Test
    fun namesTheAppBehindTheService() {
        assertEquals("Speech recognizer: Voice Search", RecognizerName.describe("com.example.speech/com.example.speech.Service") { if (it == "com.example.speech") "Voice Search" else null })
    }

    @Test
    fun fallsBackToThePackageThenToDefault() {
        assertEquals("Speech recognizer: com.example.speech", RecognizerName.describe("com.example.speech/.Service") { null })
        assertEquals("Speech recognizer: phone default", RecognizerName.describe(null) { null })
        assertEquals("Speech recognizer: phone default", RecognizerName.describe("  ") { "x" })
    }
}

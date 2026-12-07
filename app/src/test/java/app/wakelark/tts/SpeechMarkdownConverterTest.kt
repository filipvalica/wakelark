package app.wakelark.tts

import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechMarkdownConverterTest {

    @Test
    fun convert_boldToSpokenEmphasis() {
        val out = SpeechMarkdownConverter.convert("Say **hello** now")
        assertTrue(out.contains("hello"))
        assertTrue(out.contains("emphasis"))
    }

    @Test
    fun convert_empty_returnsEmpty() {
        assertTrue(SpeechMarkdownConverter.convert("").isEmpty())
    }

    @Test
    fun convert_inlineCode() {
        val out = SpeechMarkdownConverter.convert("Use `foo` here")
        assertTrue(out.contains("foo") || out.contains("code"))
    }
}

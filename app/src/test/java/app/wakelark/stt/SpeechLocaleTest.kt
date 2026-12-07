package app.wakelark.stt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class SpeechLocaleTest {
    @Test
    fun followsThePhone() {
        assertEquals("de-DE", SpeechLocale.tag(Locale.GERMANY))
        assertEquals("fr", SpeechLocale.tag(Locale.FRENCH))
        assertEquals("en-GB", SpeechLocale.tag(Locale.UK))
    }

    @Test
    fun fallsBackToEnUs() {
        assertEquals("en-US", SpeechLocale.tag(null))
        assertEquals("en-US", SpeechLocale.tag(Locale.ROOT))
        assertEquals("en-US", SpeechLocale.tag(Locale.forLanguageTag("und")))
    }

    @Test
    fun voiceMatchRespectsRegionOnlyWhenThePhoneHasOne() {
        assertTrue(SpeechLocale.voiceMatches("en", "US", Locale.US))
        assertFalse(SpeechLocale.voiceMatches("en", "GB", Locale.US))
        assertTrue(SpeechLocale.voiceMatches("fr", "CA", Locale.FRENCH))
        assertTrue(SpeechLocale.voiceMatches("en", "US", null))
    }
}

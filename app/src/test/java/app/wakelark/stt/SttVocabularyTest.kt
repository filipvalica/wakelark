package app.wakelark.stt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SttVocabularyTest {
    @Test
    fun biasComesFromTheNameAndWakePhrase() {
        val t = SttVocabulary.terms("Nova", "hey nova")
        assertEquals("Nova", t[0])
        assertEquals("hey nova", t[1])
    }

    @Test
    fun noHardCodedProductNames() {
        val t = SttVocabulary.terms("Nova", "hey nova")
        assertFalse(t.any { it.startsWith("Claude") })
    }

    @Test
    fun blankAndDuplicateTermsAreDropped() {
        val terms = SttVocabulary.terms("Nova", "Nova")
        assertEquals(1, terms.count { it == "Nova" })
        assertFalse(terms.any { it.isBlank() })
        assertFalse(SttVocabulary.terms("Nova", "  ").any { it.isBlank() })
    }
}

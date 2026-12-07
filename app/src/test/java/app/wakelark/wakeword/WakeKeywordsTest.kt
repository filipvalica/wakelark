package app.wakelark.wakeword

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The app must spot exactly the token strings the bench measured. The golden file is written
 * by temp/wf39/name-bench/keywords.py: "E" lines are sentencepiece's own encoding of a word
 * (from the model's bpe.model), "K" lines the keyword set the bench ran for a name.
 */
class WakeKeywordsTest {
    private val kw = WakeKeywords.parse(File("src/main/assets/kws/bpe.vocab").readLines())
    private val golden = javaClass.classLoader!!.getResourceAsStream("wake_keywords_golden.txt")!!.bufferedReader().readLines()

    @Test
    fun encodesWordsExactlyAsSentencepiece() {
        val words = golden.filter { it.startsWith("E ") }
        assertTrue(words.size > 200)
        for (l in words) {
            val parts = l.split(' ')
            assertEquals(l, parts.drop(2), kw.encode(parts[1]))
        }
    }

    @Test
    fun keywordSetsMatchTheBench() {
        val sets = golden.filter { it.startsWith("K ") }
        assertTrue(sets.size >= 10)
        for (l in sets) {
            val (name, want) = l.removePrefix("K ").split('|', limit = 2)
            assertEquals(name, want, kw.forName(name))
        }
    }

    @Test
    fun spellingsStartWithThePlainOneAndAreCapped() {
        val max = kw.forName("Max")!!.split('/')
        assertEquals("▁HE Y ▁MA X @wake", max.first())
        assertTrue(max.size in 2..WakeKeywords.MAX_LINES)
        assertTrue(kw.forName("Captain Kit Kat")!!.split('/').size <= WakeKeywords.MAX_LINES)
        assertEquals(listOf("MAX", "MAKS", "MACKS"), WakeKeywords.variants("MAX"))
    }

    @Test
    fun lettersOutsideTheModelHaveNoKeywords() {
        // The app then falls back to the Google recognizer for the wake phrase.
        assertNull(kw.forName("Zoë"))
        assertNull(kw.forName("   "))
        assertNull(kw.encode("É"))
    }

    @Test
    fun aVariantThatCannotBeTokenizedIsDroppedNotTheName() {
        // Only the whole words exist as pieces, so every respelling of MAX fails to encode.
        val tiny = WakeKeywords(mapOf("▁HEY" to -1f, "▁HAY" to -1f, "▁HI" to -1f, "▁HEYMAX" to -1f, "▁MAX" to -1f))
        assertEquals("▁HEY ▁MAX @wake/▁HAY ▁MAX @wake/▁HEYMAX @wake/▁HI ▁MAX @wake", tiny.forName("Max"))
        // A base spelling that cannot be encoded still means no keywords.
        assertNull(WakeKeywords(mapOf("▁HEY" to -1f, "▁HAY" to -1f)).forName("Max"))
    }
}

package app.wakelark.stt

import org.junit.Assert.assertEquals
import org.junit.Test

class WordFixesTest {
    private val fixes = WordFixes.parse("""
        Bear Hollow = Birchhollow
        bear hollow road -> Birchhollow Road
        # a comment
        Oakmere
    """.trimIndent())

    @Test
    fun heardIsReplacedByMeant() {
        assertEquals("what's on the list for Birchhollow today", fixes.apply("what's on the list for bear hollow today"))
        assertEquals("drive to Birchhollow Road", fixes.apply("drive to Bear  Hollow Road"))
    }

    @Test
    fun onlyWholeWords() {
        assertEquals("the bear hollowed it out", fixes.apply("the bear hollowed it out"))
    }

    @Test
    fun hintsAreTheMeantWordsAndBareLines() {
        assertEquals(listOf("Birchhollow", "Birchhollow Road", "Oakmere"), fixes.hints)
    }

    @Test
    fun emptyListChangesNothing() {
        assertEquals("hello", WordFixes.parse("").apply("hello"))
    }

    @Test
    fun aNameHeardAsTwoWordsIsFixedWithoutASecondLine() {
        // 2026-10-29 16:45:08: the list had the misheard form; "Birchhollow" came through as "birch hollow".
        val list = WordFixes.parse("Bear Hollow = Birchhollow")
        assertEquals("take me to Birchhollow now", list.apply("take me to birch hollow now"))
        assertEquals("take me to Birchhollow now", list.apply("take me to Bear Hollow now"))
        assertEquals("take me to Birchhollow now", list.apply("take me to Birch  Hollow now"))
        // A bare line (a hint only) gets it too.
        assertEquals("go to Birchhollow", WordFixes.parse("Birchhollow").apply("go to birch hollow"))
    }

    @Test
    fun theSplitRuleLeavesOrdinaryWordsAndShortNamesAlone() {
        val list = WordFixes.parse("Barnsall\nOakmere\nbirchhollow")
        // Both halves keep four letters, so "barns all" is not a place.
        assertEquals("I like barns all the time", list.apply("I like barns all the time"))
        // Under eight letters, or not capitalised, nothing is derived.
        assertEquals("oak mere", list.apply("oak mere"))
        assertEquals("birch hollow", WordFixes.parse("birchhollow").apply("birch hollow"))
        assertEquals(emptyList<String>(), WordFixes.splitForms("Birchhollow Road"))
        assertEquals(listOf("Birch hollow"), WordFixes.splitForms("Birchhollow").filter { it.startsWith("Birch ") })
    }

    @Test
    fun aLineTheUserWroteBeatsTheDerivedForm() {
        val list = WordFixes.parse("birch hollow = Birch Hollow Park\nBirchhollow")
        assertEquals("meet at Birch Hollow Park", list.apply("meet at birch hollow"))
    }
}

package app.wakelark.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsSanitizeTest {

    @Test
    fun sanitizeForTts_stripsMarkdownStars() {
        val raw = "This is **bold** text"
        val out = AndroidTtsEngine.sanitizeForTts(raw)
        assertFalse(out.contains("**"))
    }

    @Test
    fun sanitizeForTts_preservesReadableWords() {
        val raw = "Hello world"
        val out = AndroidTtsEngine.sanitizeForTts(raw)
        assertTrue(out.contains("Hello"))
        assertTrue(out.contains("world"))
    }

    @Test
    fun digitIds_areReadAsDigits() {
        org.junit.Assert.assertEquals("1 2 3 4 Main St, 7 7 0 0 1", spellOutDigitIds("1234 Main St, 77001"))
    }

    @Test
    fun digitIds_leaveMoneyYearsAndQuantities() {
        val raw = "about \$1500, 12,000 people, 3.14159, in 2026, 30 miles"
        org.junit.Assert.assertEquals(raw, spellOutDigitIds(raw))
    }

    @Test
    fun linksAreNotSpoken() {
        assertEquals("The full report is on their site.", stripUrls("The full report is on their site https://example.com/reports/2026?id=4."))
        assertEquals("Read the guide for details.", stripUrls("Read the [guide](https://example.org/guide) for details."))
        assertEquals("See it at.", stripUrls("See it at www.example.com."))
        assertEquals("Prices are listed.", stripUrls("Prices are listed (example.com/prices)."))
        assertEquals("Meet at 5.30 near the shop.", stripUrls("Meet at 5.30 near the shop."))
        assertEquals("", stripUrls("https://example.com/a"))
    }
}

/** The whole pipeline: SpeechNormalizer first, then the existing rules (2026-10-29 drive findings 4). */
class TtsSanitizePipelineTest {
    private fun s(t: String, use24h: Boolean = false) = ttsSanitizeText(t, use24h)

    @Test
    fun timesNoLongerLoseTheColonIntoDigits() {
        assertEquals("Dinner is at 6 44 PM.", s("Dinner is at 6:44 PM."))
        assertEquals("Dinner is at eighteen forty-four.", s("Dinner is at 18:44.", use24h = true))
        assertEquals("Dinner is at 6 PM.", s("Dinner is at 18:00."))
    }

    @Test
    fun datesDecimalsRangesMoneyDegrees() {
        assertEquals("It is 2 point 5 miles.", s("It is 2.5 miles."))
        assertEquals("Wait 5 to 10 minutes.", s("Wait 5-10 minutes."))
        assertEquals("It costs 5 dollars.", s("It costs \$5."))
        assertEquals("It is 72 degrees Fahrenheit.", s("It is 72°F."))
        assertEquals("Due October 29.", s("Due 10/29."))
        assertEquals("It costs 1,187 dollars and 43 cents.", s("It costs \$1,187.43."))
    }

    @Test
    fun contractionsKeepTheirApostrophe() {
        assertEquals("We'll be there and it's fine.", s("We'll be there and it's fine."))
        assertEquals("I'll go.", s("I’ll go."))
        // Quote marks and apostrophes not inside a word still go.
        assertEquals("He said hello today.", s("He said 'hello' today."))
        assertEquals("The dogs bowl.", s("The dogs' bowl."))
    }

    @Test
    fun commasInNumbersAreNotPauses() {
        assertEquals("About 12,000 people.", s("About 12,000 people."))
        assertEquals("One. two. three.", s("One, two, three."))
    }

    @Test
    fun existingRulesStillHold() {
        assertEquals("This is bold text", s("This is **bold** text"))
        assertEquals("Name Value", s("| Name | Value |").replace(Regex("\\s+"), " "))
        assertEquals("1 2 3 4 Main St", s("1234 Main St"))
        assertEquals("In 2026", s("In 2026"))
        assertEquals("Tom and Jerry", s("Tom & Jerry"))
        assertEquals("50 percent", s("50%"))
        assertEquals("code block omitted", s("```\nx = 1\n```").trim())
        assertEquals("Hello", s("Hello 😀"))
    }
}

/** Sanitizer quirks found on the 2026-10-29 drive. */
class TtsSanitizeQuirksTest {
    private fun s(t: String, use24h: Boolean = false) = ttsSanitizeText(t, use24h)

    @Test
    fun aQuoteBeforeTheFinalStopKeepsTheStop() {
        assertEquals("He said stop.", s("He said \"stop\"."))
        assertEquals("He said \u201Cstop.", s("He said \u201Cstop\u201D."))
        assertEquals("He said stop.", s("He said 'stop'."))
        assertEquals("He said stop. Then left.", s("He said \"stop\". Then left."))
        // The stop inside the quote was never lost.
        assertEquals("He said stop.", s("He said \"stop.\""))
    }

    @Test
    fun aQuoteBeforeTheStopAtAParagraphEndKeepsThePause() {
        assertEquals("He said stop. <pause> Next.", s("He said \"stop\".\n\nNext."))
    }

    @Test
    fun theLongArrowIsSaidAsTo() {
        assertEquals("Home to work", s("Home --> work"))
        assertEquals("Home to work", s("Home <-- work"))
        assertEquals("a to b to c", s("a -> b --> c"))
    }

    @Test
    fun dividerRowsAreStillDropped() {
        assertEquals("Name Age", s("Name | Age\n|---|---|"))
        assertEquals("Wait here.", s("Wait --- here."))
    }

    @Test
    fun spelledOutClockTimesKeepTheHyphen() {
        assertEquals("Dinner is at eighteen forty-four.", s("Dinner is at 18:44.", use24h = true))
        assertEquals("Leave at twenty-one fifty-nine.", s("Leave at 21:59.", use24h = true))
        // Other hyphens still become spaces.
        assertEquals("A well known place.", s("A well-known place."))
        assertEquals("It is a state of the art tool.", s("It is a state-of-the-art tool."))
    }
}

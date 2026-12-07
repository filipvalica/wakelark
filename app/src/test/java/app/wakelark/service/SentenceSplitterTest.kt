package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Test

/** SentenceSplitter: feed() returns each sentence as soon as it is complete in the token stream; flush() returns the remainder at end of stream. Abbreviations, initialisms, a.m./p.m. and decimals split across chunks never end a sentence. */
class SentenceSplitterTest {

    @Test
    fun emitsSentenceOnlyWhenComplete() {
        val s = SentenceSplitter()
        assertEquals(emptyList<String>(), s.feed("Hello there"))
        assertEquals(listOf("Hello there."), s.feed("."))
    }

    @Test
    fun doesNotSplitOnAbbreviation() {
        val s = SentenceSplitter()
        assertEquals(emptyList<String>(), s.feed("Dr. Smith arrived"))
        assertEquals(listOf("Dr. Smith arrived."), s.feed("."))
    }

    @Test
    fun doesNotSplitOnDecimalNumber() {
        val s = SentenceSplitter()
        assertEquals(emptyList<String>(), s.feed("It costs 3.5 dollars"))
        assertEquals(listOf("It costs 3.5 dollars."), s.feed("."))
    }

    @Test
    fun handlesSentenceSplitAcrossChunkBoundary() {
        val s = SentenceSplitter()
        assertEquals(emptyList<String>(), s.feed("The qui"))
        assertEquals(emptyList<String>(), s.feed("ck brown fox"))
        assertEquals(listOf("The quick brown fox."), s.feed(". "))
    }

    @Test
    fun emitsMultipleSentencesFromOneChunk() {
        val s = SentenceSplitter()
        assertEquals(listOf("One.", "Two.", "Three."), s.feed("One. Two. Three."))
    }

    @Test
    fun handlesQuestionAndExclamation() {
        val s = SentenceSplitter()
        assertEquals(listOf("Are you there?", "Yes!"), s.feed("Are you there? Yes!"))
    }

    @Test
    fun flushReturnsTrailingPartial() {
        val s = SentenceSplitter()
        s.feed("No terminator here")
        assertEquals(listOf("No terminator here"), s.flush())
    }

    @Test
    fun flushIsEmptyWhenNothingPending() {
        val s = SentenceSplitter()
        s.feed("Complete.")
        assertEquals(emptyList<String>(), s.flush())
    }

    @Test
    fun ignoresEmptyAndWhitespaceChunks() {
        val s = SentenceSplitter()
        assertEquals(emptyList<String>(), s.feed(""))
        assertEquals(emptyList<String>(), s.feed("   "))
        assertEquals(listOf("Hi."), s.feed("Hi."))
    }

    private val MERIDIEM = "The Clock app no longer shows a 7 a.m. alarm, only the 7:20 a.m. one."

    private fun all(chunks: List<String>): List<String> {
        val s = SentenceSplitter()
        return chunks.flatMap { s.feed(it) } + s.flush()
    }

    @Test
    fun meridiemWholeIsOneSentence() {
        assertEquals(listOf(MERIDIEM), all(listOf(MERIDIEM)))
    }

    @Test
    fun meridiemChunkedAtTheDotIsOneSentence() {
        assertEquals(listOf(MERIDIEM), all(listOf("The Clock app no longer shows a 7 a.", "m. alarm, only the 7:20 a.", "m. one.")))
    }

    @Test
    fun meridiemSplitAtEveryCharacterPositionIsOneSentence() {
        for (cut in 1 until MERIDIEM.length) {
            assertEquals("cut at $cut", listOf(MERIDIEM), all(listOf(MERIDIEM.substring(0, cut), MERIDIEM.substring(cut))))
        }
    }

    @Test
    fun meridiemAtTheEndOfAReplyIsFlushed() {
        assertEquals(listOf("Set for 7 a.m."), all(listOf("Set for 7 a.", "m.")))
        assertEquals(listOf("Set for 7 p.m."), all(listOf("Set for 7 p.m.")))
    }

    @Test
    fun meridiemThenANewSentenceStillSplits() {
        assertEquals(listOf("Set for 7 a.m.", "Anything else?"), all(listOf("Set for 7 a.m. Anything else?")))
        assertEquals(listOf("Set for 7 a.m.", "Anything else?"), all(listOf("Set for 7 a.", "m. Anything else?")))
    }

    @Test
    fun initialismsAreOneToken() {
        assertEquals(listOf("He lives in the U.S. now."), all(listOf("He lives in the U.S. now.")))
        assertEquals(listOf("He lives in the U.S. now."), all(listOf("He lives in the U.", "S. now.")))
        assertEquals(listOf("Use e.g. a ruler."), all(listOf("Use e.g. a ruler.")))
    }

    @Test
    fun aTrailingShortTokenDotWaitsForTheNextChunk() {
        val s = SentenceSplitter()
        assertEquals(emptyList<String>(), s.feed("Set for 7 a."))
        assertEquals(emptyList<String>(), s.feed("m."))
        assertEquals(listOf("Set for 7 a.m."), s.flush())
    }

    @Test
    fun anOrdinarySentenceStillEndsAtOnce() {
        val s = SentenceSplitter()
        assertEquals(listOf("The alarm is set."), s.feed("The alarm is set."))
    }

    // v54: a decimal split across chunks is never cut at the point.

    @Test
    fun holdsATrailingDigitDotUntilTheNextChunk() {
        val s = SentenceSplitter()
        assertEquals(emptyList<String>(), s.feed("The speech speed is 1."))
        assertEquals(emptyList<String>(), s.feed("3 times"))
        assertEquals(listOf("The speech speed is 1.3 times."), s.feed("."))
    }

    @Test
    fun decimalsStayWholeChunkedAndUnchunked() {
        for (text in listOf("It costs 2.50 today.", "Use version v1.2 now.", "Wake at 7 a.m. sharp.", "Speed is 1.3 times.")) {
            val whole = SentenceSplitter()
            assertEquals(listOf(text), whole.feed(text) + whole.flush())
            for (cut in 1 until text.length) {
                val s = SentenceSplitter()
                val out = s.feed(text.substring(0, cut)) + s.feed(text.substring(cut)) + s.flush()
                assertEquals("cut at $cut of '$text'", listOf(text), out)
            }
        }
    }

    @Test
    fun aSentenceEndingInADigitStillEndsWhenTheNextSentenceStarts() {
        val s = SentenceSplitter()
        assertEquals(emptyList<String>(), s.feed("That is chapter 3."))
        assertEquals(listOf("That is chapter 3."), s.feed(" Next"))
        assertEquals(listOf("Next."), s.feed(".") )
    }

    @Test
    fun flushEmitsAHeldDigitDot() {
        val s = SentenceSplitter()
        assertEquals(emptyList<String>(), s.feed("The answer is 3."))
        assertEquals(listOf("The answer is 3."), s.flush())
    }
}

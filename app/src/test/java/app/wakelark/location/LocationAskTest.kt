package app.wakelark.location

import app.wakelark.location.LocationAsk.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationAskTest {
    private fun asked(text: String = "what's the weather"): LocationAsk = LocationAsk().also { it.ask(text, 0L) }

    @Test
    fun yesSendsTheRequestWithConsentOnce() {
        val a = asked()
        assertEquals(Step.Send("what's the weather", true), a.answer("yes", 1_000L))
        assertTrue(a.hasConsent("what's the weather"))
        assertTrue(a.takeConsent("what's the weather"))
        assertFalse(a.takeConsent("what's the weather"))
    }

    @Test
    fun consentIsOnlyForTheRequestAskedAbout() {
        val a = asked()
        a.answer("yes please", 1_000L)
        assertFalse(a.takeConsent("something else"))
    }

    @Test
    fun noAsksForAPlaceAndTheAnswerJoinsTheRequest() {
        val a = asked("nearest gas station")
        assertEquals(Step.Ask(LocationAsk.PLACE_LINE), a.answer("no", 1_000L))
        assertEquals(Step.Send("nearest gas station in 62701", false), a.answer("six two seven zero one", 2_000L))
        val b = asked()
        b.answer("no thanks", 1L)
        assertEquals(Step.Send("what's the weather in Austin Texas", false), b.answer("Austin, Texas", 2L))
    }

    @Test
    fun neverMindEndsItAndAnythingElseIsANewRequest() {
        val a = asked(); a.answer("no", 1L)
        assertEquals(Step.End("Okay."), a.answer("never mind", 2L))
        val b = asked()
        assertEquals(Step.NotMine, b.answer("set a timer for five minutes", 1L))
        assertEquals(Step.NotMine, b.answer("yes", 2L))   // the question is gone after a new request
        val c = asked(); c.answer("no", 1L)
        assertEquals(Step.NotMine, c.answer("set a timer for five minutes and then call sam please", 2L))
    }

    @Test
    fun theQuestionLapses() {
        val a = asked()
        assertEquals(Step.NotMine, a.answer("yes", LocationAsk.LAPSE_MS + 1))
    }

    @Test
    fun placeAnswersAreZipsOrShortNames() {
        assertEquals("62701", LocationAsk.placeFrom("62701"))
        assertEquals("62701", LocationAsk.placeFrom("it's six two seven zero one"))
        assertEquals("Austin Texas", LocationAsk.placeFrom("austin, texas"))
        assertEquals(null, LocationAsk.placeFrom("call 555 0100 now"))
        assertEquals(null, LocationAsk.placeFrom(""))
    }
}

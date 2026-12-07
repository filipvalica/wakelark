package app.wakelark.calls

import app.wakelark.calls.CallFlow.Candidate
import app.wakelark.calls.CallFlow.Kind
import app.wakelark.calls.CallFlow.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallFlowTest {
    private val book = listOf(
        Candidate(1, "Natalie Smith", "111", Kind.MOBILE, starred = true),
        Candidate(1, "Natalie Smith", "112", Kind.WORK, starred = true),
        Candidate(2, "Natalie Jones", "222", Kind.MOBILE),
        Candidate(3, "Maria Lopez", "333", Kind.MOBILE),
        Candidate(4, "Mariana Ruiz", "444", Kind.MOBILE),
        Candidate(5, "Dan Park", "555", Kind.HOME),
        Candidate(6, "Dan Price", "666", Kind.MOBILE),
    )
    private val memory = HashMap<String, Long>()
    private val flow = CallFlow({ book }, { memory[it] }, { k, v -> memory[k] = v }, requireYes = { false })

    private fun countdown(s: String) = (flow.handle(s) as Step.Countdown).text

    @Test
    fun starredContactWinsATie() {
        assertEquals("Calling Natalie Smith, mobile.", countdown("call Natalie"))
        assertEquals(Step.Dial("111", "Natalie Smith"), flow.commit())
    }

    @Test
    fun numberKindAsked() {
        assertEquals("Calling Natalie Smith, work.", countdown("call natalie at work"))
        assertEquals(Step.Dial("112", "Natalie Smith"), flow.commit())
    }

    @Test
    fun exactNameBeatsPrefix() {
        assertEquals("Calling Maria Lopez.", countdown("call Maria"))
    }

    @Test
    fun misspelledNameStillMatches() {
        assertEquals("Calling Natalie Jones.", countdown("call nataly jones"))
    }

    @Test
    fun askWhichAndRemember() {
        assertEquals(Step.Say("Dan Park or Dan Price?"), flow.handle("call Dan"))
        assertEquals("Calling Dan Price.", countdown("price"))
        flow.commit()
        // The second time, no question.
        assertEquals("Calling Dan Price.", countdown("call dan"))
    }

    @Test
    fun ordinalAnswer() {
        flow.handle("call Dan")
        assertEquals("Calling Dan Park.", countdown("the first one"))
    }

    @Test
    fun cancelOrAnythingElseStopsTheCountdown() {
        countdown("call Maria")
        assertEquals(Step.Cancelled, flow.handle("cancel"))
        assertEquals(Step.NotMine, flow.commit())
        countdown("call Maria")
        assertEquals(Step.Cancelled, flow.handle("wait a second"))
        countdown("call Maria")
        assertEquals(Step.Dial("333", "Maria Lopez"), flow.handle("yes"))
    }

    @Test
    fun unknownName() {
        assertEquals(Step.Say("I couldn't find zelda in your contacts."), flow.handle("call Zelda"))
        assertEquals(CallFlow.State.IDLE, flow.state)
    }

    @Test
    fun incomingCall() {
        assertEquals("Call from Natalie Smith. Answer?", flow.incoming("Natalie Smith"))
        assertEquals(Step.Answer, flow.handle("yes"))
        flow.incoming("Dan")
        assertEquals(Step.Cancelled, flow.handle("no"))
        flow.incoming("Dan")
        assertEquals(Step.Cancelled, flow.silence())
        flow.incoming("Dan")
        assertTrue(flow.callGone())
        assertEquals(CallFlow.State.IDLE, flow.state)
    }

    @Test
    fun newTextReadsBackRecipientAndWords() {
        assertEquals("To Maria Lopez: On my way.\u2029Sending.", countdown("text Maria saying on my way"))
        assertEquals(Step.SendText("333", "Maria Lopez", "On my way."), flow.commit())
        assertEquals("To Natalie Smith: See you at six.\u2029Sending.", countdown("send a text to Natalie that says see you at six"))
        assertEquals(Step.Cancelled, flow.handle("cancel"))
        assertEquals(Step.Say("What should I say to Dan?"), flow.handle("send a message to Dan Price"))
        assertEquals("To Dan Price: Running late.\u2029Sending.", countdown("running late"))
    }

    @Test
    fun spellingsThatSoundTheSame() {
        val f = CallFlow({ listOf(
            Candidate(10, "Raphael Moss", "100", Kind.MOBILE),
            Candidate(11, "Rafael Novak", "110", Kind.MOBILE, starred = true),
        ) })
        // 2026-10-27 19:17: a "ph" spelling picked the other contact; the starred one is meant.
        assertEquals("Calling Rafael Novak.", (f.handle("call Raphael") as Step.Countdown).text)
    }

    @Test
    fun parseOnlyRealCallRequests() {
        assertEquals(CallCommand("natalie", null), CallCommand.parse("Call Natalie"))
        assertEquals(CallCommand("maria", Kind.MOBILE), CallCommand.parse("can you call Maria on her cell please"))
        assertNull(CallCommand.parse("call it a day"))
        assertNull(CallCommand.parse("call me back later"))
        assertNull(CallCommand.parse("what do you call a baby goat"))
        assertNull(CallCommand.parse("call a taxi"))
    }

    @Test
    fun aSilentWhichOneCanBeAskedAgainAndKeepsItsChoices() {
        assertEquals(Step.Say("Dan Park or Dan Price?"), flow.handle("call Dan"))
        assertTrue(flow.reasksOnSilence)
        assertEquals(listOf("Dan Park", "Dan Price"), flow.choiceNames())
        // Asking again does not touch the flow: the second answer still works.
        assertEquals(Step.Countdown("Calling Dan Price."), flow.handle("the second one"))
        assertTrue(!flow.reasksOnSilence)
        assertEquals(emptyList<String>(), flow.choiceNames())
    }

    @Test
    fun onlyTheFlowsOwnQuestionsAreAskedAgain() {
        assertTrue(!flow.reasksOnSilence)
        flow.incoming("Dan Park")
        assertTrue(!flow.reasksOnSilence)  // a ringing call stays ringing on silence
        flow.reset()
        countdown("call Maria")
        assertTrue(!flow.reasksOnSilence)  // the 3 s window dials when it runs out
    }

    @Test
    fun callsALookedUpNumberAfterTheCancelWindow() {
        assertEquals("Calling +18005550100.", countdown("call +1 800-555-0100"))
        assertEquals(Step.Dial("+18005550100", "+18005550100"), flow.commit())
        assertNull(CallFlow.dialedNumber("call 12345"))
        assertNull(CallFlow.dialedNumber("call Natalie"))
    }
}

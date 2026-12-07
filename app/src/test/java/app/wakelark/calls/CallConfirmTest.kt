package app.wakelark.calls

import app.wakelark.calls.CallFlow.Candidate
import app.wakelark.calls.CallFlow.Kind
import app.wakelark.calls.CallFlow.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A new text through CallFlow also waits for a spoken yes by default; calls keep the countdown. */
class CallConfirmTest {
    private val book = listOf(
        Candidate(1, "Natalie Smith", "111", Kind.MOBILE),
        Candidate(2, "Maria Lopez", "333", Kind.MOBILE),
    )
    private var yes = true
    private val flow = CallFlow({ book }, requireYes = { yes })
    private val P = "\u2029"

    private fun say(s: String) = (flow.handle(s) as Step.Say).text

    @Test
    fun newTextReadsBackAndAsks() {
        assertEquals("To Maria Lopez: On my way.${P}Send it?", say("text Maria saying on my way"))
        assertEquals(CallFlow.State.CONFIRMING, flow.state)
        assertTrue(flow.awaitingAnswer)
        assertEquals(Step.SendText("333", "Maria Lopez", "On my way."), flow.handle("yes"))
        assertEquals(CallFlow.State.IDLE, flow.state)
    }

    @Test
    fun onlyAPlainYesSends() {
        for (other in listOf("hmm", "wait", "no", "yes but say later", "okay so anyway")) {
            flow.reset()
            say("text Maria saying on my way")
            val step = flow.handle(other)
            assertTrue(other, step !is Step.SendText)
        }
    }

    @Test
    fun changeItRestartsDictation() {
        say("text Natalie saying running late")
        assertEquals("What should I say to Natalie?", say("change it"))
        assertEquals("To Natalie Smith: Five minutes.${P}Send it?", say("five minutes"))
        assertEquals("To Natalie Smith: Ten minutes.${P}Send it?", say("change it to ten minutes"))
        assertEquals(Step.SendText("111", "Natalie Smith", "Ten minutes."), flow.handle("send it"))
    }

    @Test
    fun cancelAndSilenceStop() {
        say("text Natalie saying running late")
        assertEquals(Step.Cancelled, flow.handle("cancel"))
        say("text Natalie saying running late")
        assertEquals(Step.Cancelled, flow.silence())
    }

    @Test
    fun callsStillUseTheCountdown() {
        assertEquals("Calling Natalie Smith.", (flow.handle("call Natalie") as Step.Countdown).text)
        assertEquals(Step.Dial("111", "Natalie Smith"), flow.commit())
    }

    @Test
    fun theOptInModeCountsDown() {
        yes = false
        assertEquals("To Maria Lopez: On my way.${P}Sending.", (flow.handle("text Maria saying on my way") as Step.Countdown).text)
        assertEquals(Step.SendText("333", "Maria Lopez", "On my way."), flow.commit())
    }
}

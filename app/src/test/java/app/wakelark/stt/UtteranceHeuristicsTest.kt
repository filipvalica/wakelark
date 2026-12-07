package app.wakelark.stt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UtteranceHeuristicsTest {
    @Test
    fun `fragments cut off by a thinking pause look unfinished`() {
        // Real cutoffs from 2026-10-24 testing.
        assertTrue(UtteranceHeuristics.looksUnfinished("actually"))
        assertTrue(UtteranceHeuristics.looksUnfinished("I have to"))
        assertTrue(UtteranceHeuristics.looksUnfinished("number one"))
        assertTrue(UtteranceHeuristics.looksUnfinished("so the next thing I want is the"))
        assertTrue(UtteranceHeuristics.looksUnfinished("check the drywall order and"))
        assertTrue(UtteranceHeuristics.looksUnfinished("first of all,"))
        assertTrue(UtteranceHeuristics.looksUnfinished("so first of all"))  // 12:01:33, sent as a fragment on v6
        assertTrue(UtteranceHeuristics.looksUnfinished("okay so the thing is"))
        assertTrue(UtteranceHeuristics.looksUnfinished("well I've noticed"))
    }

    @Test
    fun `complete thoughts are sent immediately`() {
        assertFalse(UtteranceHeuristics.looksUnfinished("so far I'm getting all your responses"))
        assertFalse(UtteranceHeuristics.looksUnfinished("I'm testing now without using a headset"))
        assertFalse(UtteranceHeuristics.looksUnfinished("what is on my task list today?"))
        assertFalse(UtteranceHeuristics.looksUnfinished("so the acknowledgment tones are fixed"))
        assertFalse(UtteranceHeuristics.looksUnfinished("can you restate all the open issues please"))
        assertTrue(UtteranceHeuristics.looksUnfinished("hey Isaac can you"))
        assertTrue(UtteranceHeuristics.looksUnfinished("so could you"))
        assertFalse(UtteranceHeuristics.looksUnfinished(""))
        // Confirmations for the voice edit gate must not sit in a continuation wait.
        assertFalse(UtteranceHeuristics.looksUnfinished("Yes, go ahead."))
        assertFalse(UtteranceHeuristics.looksUnfinished("nope"))
        // Lead-ins he pauses after must wait for the rest (12:27:36).
        assertTrue(UtteranceHeuristics.looksUnfinished("yeah"))
        assertTrue(UtteranceHeuristics.looksUnfinished("no no actually"))
        assertTrue(UtteranceHeuristics.looksUnfinished("we can see when my responses get cut off because it doesn't"))
    }

    @Test
    fun `long turns get a short grace wait, short complete ones none`() {
        val long = "right so let's continue testing what do you think would be valuable for us to test now"
        org.junit.Assert.assertEquals(UtteranceHeuristics.LONG_TURN_WAIT_MS, UtteranceHeuristics.continuationWaitMs(long))
        org.junit.Assert.assertEquals(0L, UtteranceHeuristics.continuationWaitMs("what is on my task list today?"))
        org.junit.Assert.assertEquals(UtteranceHeuristics.UNFINISHED_WAIT_MS, UtteranceHeuristics.continuationWaitMs("so first of all"))
        org.junit.Assert.assertEquals(0L, UtteranceHeuristics.continuationWaitMs("yes"))
    }

    @Test
    fun `a sentence left hanging may go past the usual cap, a finished one may not`() {
        // 2026-10-29 16:50:22, word for word: the fourth piece of a dictated note ended on "but I".
        val hanging = "listening to my response at which point I can just say cancel but I"
        org.junit.Assert.assertEquals(UtteranceHeuristics.MAX_HANGING_CONTINUATIONS, UtteranceHeuristics.maxContinuations(hanging))
        org.junit.Assert.assertTrue(3 < UtteranceHeuristics.maxContinuations(hanging))
        for (t in listOf("so then it ends and", "I think the plan works but", "we could go with the first one or")) {
            org.junit.Assert.assertEquals(t, UtteranceHeuristics.MAX_HANGING_CONTINUATIONS, UtteranceHeuristics.maxContinuations(t))
        }
        // Complete-looking pieces keep the cap: it guards a speaker who never stops.
        for (t in listOf("that is all I wanted to say about the dictated note today", "set a ten minute timer for the pasta")) {
            org.junit.Assert.assertEquals(t, UtteranceHeuristics.MAX_CONTINUATIONS, UtteranceHeuristics.maxContinuations(t))
        }
    }

    @Test
    fun `acknowledgements of a reply are sent at once, bare lead-ins still wait`() {
        // From the 2026-10-29 drive log: each of these waited 2.5 s before it was sent.
        for (t in listOf("yeah understood", "got it understood", "continue", "thumbs up", "Understood.", "Got it", "okay got it")) {
            org.junit.Assert.assertFalse(t, UtteranceHeuristics.looksUnfinished(t))
            org.junit.Assert.assertEquals(t, 0L, UtteranceHeuristics.continuationWaitMs(t))
        }
        // A lead-in that carries on is not an acknowledgement.
        for (t in listOf("yeah", "okay", "yeah understood but", "got it and", "continue with")) {
            org.junit.Assert.assertTrue(t, UtteranceHeuristics.looksUnfinished(t))
        }
    }

    @org.junit.Test
    fun aSentenceLeftOnAConnectorWaitsLonger() {
        // 2026-11-17 18:05: "...I don't know if it's because" was sent after 2.5 s while he was still thinking.
        org.junit.Assert.assertEquals(UtteranceHeuristics.CONNECTOR_WAIT_MS, UtteranceHeuristics.continuationWaitMs("I don't know if it's because"))
        org.junit.Assert.assertEquals(6_000L, UtteranceHeuristics.continuationWaitMs("I was going to say and", unfinishedWaitMs = 6_000L))
        for (t in listOf("turn the flashlight on", "turn keep listening on", "set a timer for", "yes but")) {
            org.junit.Assert.assertTrue(t, UtteranceHeuristics.continuationWaitMs(t) < UtteranceHeuristics.CONNECTOR_WAIT_MS)
        }
    }
}

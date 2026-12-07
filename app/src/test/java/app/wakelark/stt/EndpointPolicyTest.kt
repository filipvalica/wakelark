package app.wakelark.stt

import app.wakelark.stt.EndpointPolicy.SHORT_GRACE_MS
import org.junit.Assert.assertEquals
import org.junit.Test

class EndpointPolicyTest {
    private val pause = 1800L

    @Test
    fun quickCommandsKeepTheFastWait() {
        assertEquals(SHORT_GRACE_MS, EndpointPolicy.graceMs("what time is it", 1_200, pause))
        assertEquals(SHORT_GRACE_MS, EndpointPolicy.graceMs("yes", 400, pause))
        assertEquals(SHORT_GRACE_MS, EndpointPolicy.graceMs("great thank you", 900, pause))
        assertEquals(SHORT_GRACE_MS, EndpointPolicy.graceMs("set a ten minute timer", 2_200, pause))
        assertEquals(SHORT_GRACE_MS, EndpointPolicy.graceMs("", 0, pause))
    }

    @Test
    fun anAnswerInProgressGetsThePauseAllowance() {
        // 2026-10-27 18:28:00, word for word: sent after 0.9 s while the user was still answering.
        assertEquals(pause, EndpointPolicy.graceMs("right I think it needs to pull reputable sources first", 4_200, pause))
        // Long speech with few recognized words still counts.
        assertEquals(pause, EndpointPolicy.graceMs("so the", 5_000, pause))
        // 2026-10-28 16:47:09: six words, under the v36 threshold, sent mid-thought.
        assertEquals(pause, EndpointPolicy.graceMs("that worked for the first try", 2_700, pause))
        // A sentence left hanging on a connector, even a short one.
        assertEquals(pause, EndpointPolicy.graceMs("I want to add that and", 2_000, pause))
    }

    @Test
    fun theAllowanceNeverDropsBelowTheFastWait() {
        assertEquals(SHORT_GRACE_MS, EndpointPolicy.graceMs("right I think it needs to pull reputable sources first", 4_200, 300))
    }

    @Test
    fun speechThatResumesAfterAnEndKeepsTheLongAllowance() {
        // 2026-10-29 16:32:13, word for word: five words, 1.9 s of speech, Google ended and he carried on.
        assertEquals(SHORT_GRACE_MS, EndpointPolicy.graceMs("I was able to test", 1_868, pause))
        assertEquals(pause, EndpointPolicy.graceMs("I was able to test", 1_868, pause, resumed = true))
        // Even a one-word piece: the resume proves the pause was thinking.
        assertEquals(pause, EndpointPolicy.graceMs("yes", 500, pause, resumed = true))
        // The allowance still comes from Settings and never drops below the fast wait.
        assertEquals(SHORT_GRACE_MS, EndpointPolicy.graceMs("I was able to test", 1_868, 300, resumed = true))
        assertEquals(2_400L, EndpointPolicy.graceMs("hello", 400, 2_400, resumed = true))
    }

    /** A complete phone command gets the short grace whatever its length (drive 2026-10-29, findings 5.2). */
    @Test
    fun completeCommandUsesTheShortGrace() {
        assertEquals(EndpointPolicy.SHORT_GRACE_MS, EndpointPolicy.graceMs("take a photo", 800, 1800))
        assertEquals(EndpointPolicy.SHORT_GRACE_MS, EndpointPolicy.graceMs("hey isaac can you please take a photo of the road now", 4_000, 1800))
        // Carrying on after a pause, or a Look that a question may follow, keeps the long allowance.
        assertEquals(1800L, EndpointPolicy.graceMs("hey isaac can you please take a photo of the road now", 4_000, 1800, resumed = true))
        assertEquals(1800L, EndpointPolicy.graceMs("take a picture of this piece and tell me", 4_000, 1800))
    }

    @Test
    fun roadNoiseDoesNotHoldTheTurnOpen() {
        // 2026-11-12 12:56:37: words done at t=0, then "speech started" every 0.45 s with no words.
        val grace = SHORT_GRACE_MS
        // A speech start 0.4 s after the words (at 1) holds the turn for the lag, so a real restart can show its words.
        assertEquals(EndpointPolicy.RESUME_LAG_MS, EndpointPolicy.fallbackDelayMs(400, 1, 400, grace))
        // A start near the deadline cannot hold it past grace + lag after the words.
        assertEquals(1 + grace + EndpointPolicy.RESUME_LAG_MS - 2_000, EndpointPolicy.fallbackDelayMs(2_000, 1, 2_000, grace))
        // Noise 5 s later cannot push past the cap: the deadline has passed, so the delay is not positive.
        assertEquals(true, EndpointPolicy.fallbackDelayMs(5_000, 1, 5_000, grace) <= 0)
        // No noise: the plain pause after the words.
        assertEquals(grace - 200, EndpointPolicy.fallbackDelayMs(201, 1, 0, grace))
        // Before any words the old rule holds.
        assertEquals(grace, EndpointPolicy.fallbackDelayMs(9_000, 0, 9_000, grace))
    }

    @Test
    fun aNewSegmentWithoutABlankPartialIsBanked() {
        // 2026-11-12 12:54:10: these went to the assistant as only the last segment.
        assertEquals(true, app.wakelark.stt.SttSegments.startsNew("Did you hear my last response", "It"))
        assertEquals(true, app.wakelark.stt.SttSegments.startsNew("It takes you a long time now to", "Uh"))
        assertEquals(true, app.wakelark.stt.SttSegments.startsNew("Uh stop listening and start thinking", "But"))
        // Revisions and growth are the same segment.
        assertEquals(false, app.wakelark.stt.SttSegments.startsNew("Can you ad", "Can you adjust"))
        assertEquals(false, app.wakelark.stt.SttSegments.startsNew("Hey Is", "Hey"))
        assertEquals(false, app.wakelark.stt.SttSegments.startsNew("Hey", "Hello there friend"))
        assertEquals(false, app.wakelark.stt.SttSegments.startsNew("", "It"))
    }

    @Test
    fun aBankedSegmentDoesNotJoinANewWholeCommand() {
        // 2026-11-26 18:10: "play music" was banked, then "stop playing music" came; the joined "play music stop playing music" ran as Play.
        assertEquals("stop playing music", app.wakelark.stt.SttSegments.join("play music", " stop playing music"))
        assertEquals("pause", app.wakelark.stt.SttSegments.join("play music", "pause"))
        // A sentence cut by a partial reset still joins.
        assertEquals("Did you hear my last response It", app.wakelark.stt.SttSegments.join("Did you hear my last response", "It"))
        // A sentence followed by a media word is not a repeated command: it still joins.
        assertEquals("tell Alex thanks pause", app.wakelark.stt.SttSegments.join("tell Alex thanks", "pause"))
        // The final that already holds the banked words is left alone.
        assertEquals("play music and stop", app.wakelark.stt.SttSegments.join("play music", "play music and stop"))
        assertEquals("hello", app.wakelark.stt.SttSegments.join("", "hello"))
    }

    @Test
    fun noFinalAfterEndOfSpeechPromotesEarlyAndLeavesTheRestOfThePauseToListenOn() {
        // 2026-11-14: "...you cut me off on my last" was sent after a deaf 2.5 s wait.
        assertEquals(EndpointPolicy.PROMOTE_WAIT_MS, EndpointPolicy.fallbackWaitMs(2_500, longWait = true, hasWords = true))
        assertEquals(1_800L, EndpointPolicy.remainingAfterPromoteMs(1_800))
        // Quick commands, no words, or almost nothing left keep the plain wait.
        assertEquals(2_500L, EndpointPolicy.fallbackWaitMs(2_500, longWait = false, hasWords = true))
        assertEquals(2_500L, EndpointPolicy.fallbackWaitMs(2_500, longWait = true, hasWords = false))
        assertEquals(1_000L, EndpointPolicy.fallbackWaitMs(1_000, longWait = true, hasWords = true))
        assertEquals(0L, EndpointPolicy.remainingAfterPromoteMs(150))
        assertEquals(0L, EndpointPolicy.remainingAfterPromoteMs(-50))
    }

    @org.junit.Test
    fun speechWithNoWordsYetGetsTheLongPause() {
        // 2026-11-17 17:50:24 in the car: speech with no partial yet closed on the 0.9 s grace and the sentence was lost.
        org.junit.Assert.assertEquals(2500L, EndpointPolicy.graceMs("", 900L, 2500L))
        org.junit.Assert.assertEquals(EndpointPolicy.SHORT_GRACE_MS, EndpointPolicy.graceMs("", 300L, 2500L))
        org.junit.Assert.assertEquals(EndpointPolicy.SHORT_GRACE_MS, EndpointPolicy.graceMs("take a photo", 900L, 2500L))
    }
}

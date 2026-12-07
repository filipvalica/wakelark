package app.wakelark.service

import app.wakelark.service.InterruptPolicy.Mode
import app.wakelark.service.TalkOverConfirm.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TalkOverConfirmTest {
    @Test
    fun aSecondShortSoundSoonAfterAResumedOneIsStop() {
        // 2026-11-13 18:42:14, :17, :19: gaps of 2.9 s and 2.0 s after each resume.
        assertTrue(TalkOverConfirm.repeatIsStop(0))
        assertTrue(TalkOverConfirm.repeatIsStop(2_000))
        assertTrue(TalkOverConfirm.repeatIsStop(TalkOverConfirm.REPEAT_STOP_MS))
    }

    @Test
    fun aFirstOrALateShortSoundStaysNoise() {
        assertFalse(TalkOverConfirm.repeatIsStop(null))
        assertFalse(TalkOverConfirm.repeatIsStop(TalkOverConfirm.REPEAT_STOP_MS + 1))
        assertFalse(TalkOverConfirm.repeatIsStop(-1))
    }

    @Test
    fun noWordsInsideTheWindowKeepWaiting() = assertEquals(Verdict.WAIT, TalkOverConfirm.decide(600, false))

    @Test
    fun noWordsAtTheWindowResume() {
        assertEquals(Verdict.RESUME, TalkOverConfirm.decide(1_200, false))
        assertEquals(Verdict.RESUME, TalkOverConfirm.decide(2_000, false))
    }

    @Test
    fun wordsCommitAtAnyTime() {
        assertEquals(Verdict.COMMIT, TalkOverConfirm.decide(100, true))
        assertEquals(Verdict.COMMIT, TalkOverConfirm.decide(1_300, true))
    }

    @Test
    fun speechUnderWayWithNoWordsWaitsOnceMoreUpToTwoSeconds() {
        assertEquals(800L, TalkOverConfirm.extendMs(true, 1_200, false))
        assertEquals(700L, TalkOverConfirm.extendMs(true, 1_300, false))
    }

    @Test
    fun noExtensionWithoutSpeechAfterOneAlreadyUsedOrPastTheCap() {
        assertEquals(0L, TalkOverConfirm.extendMs(false, 1_200, false))
        assertEquals(0L, TalkOverConfirm.extendMs(true, 1_200, true))
        assertEquals(0L, TalkOverConfirm.extendMs(true, 2_000, false))
    }

    @Test
    fun wordsJustAfterATalkOverResumeKeepTheInterruption() {
        // 2026-11-07 17:22:14: "please stop" arrived 193 ms after the resume and was dropped.
        assertTrue(TalkOverConfirm.keepLateWords(193, true, "please stop"))
        assertTrue(TalkOverConfirm.keepLateWords(1_500, true, "stop"))
    }

    @Test
    fun lateBlankOrStaleOrUnrelatedResultsAreStillIgnored() {
        // 17:22:10.688: the blank result 152 ms after a noise resume must not stop the reply (v46 traffic fix).
        assertFalse(TalkOverConfirm.keepLateWords(152, true, ""))
        assertFalse(TalkOverConfirm.keepLateWords(152, true, "   "))
        assertFalse(TalkOverConfirm.keepLateWords(1_501, true, "stop"))
        assertFalse(TalkOverConfirm.keepLateWords(200, false, "stop"))
        assertFalse(TalkOverConfirm.keepLateWords(-5, true, "stop"))
    }

    @Test
    fun aResumedReplyKeepsItsHookUnlessANewOneWasSet() {
        val saved: () -> Unit = {}
        val newer: () -> Unit = {}
        assertEquals(saved, TalkOverConfirm.restoreHook(null, saved))
        assertEquals(newer, TalkOverConfirm.restoreHook(newer, saved))
        assertEquals(null, TalkOverConfirm.restoreHook<() -> Unit>(null, null))
    }

    @Test
    fun interruptingFallsBackToTheOldSwitches() {
        assertEquals(Mode.AUTO, InterruptPolicy.resolve(null, talkOverSwitch = true, bargeInSwitch = true))
        assertEquals(Mode.WAKE, InterruptPolicy.resolve(null, talkOverSwitch = false, bargeInSwitch = true))
        assertEquals(Mode.OFF, InterruptPolicy.resolve(null, talkOverSwitch = true, bargeInSwitch = false))
    }

    @Test
    fun storedModeWinsOverTheSwitches() {
        assertEquals(Mode.AUTO, InterruptPolicy.resolve("auto", false, false))
        assertEquals(Mode.TALK, InterruptPolicy.resolve("talk", false, false))
        assertEquals(Mode.TALK, InterruptPolicy.resolve("both", false, false))
        assertEquals(Mode.WAKE, InterruptPolicy.resolve("WAKE", true, true))
        assertEquals(Mode.OFF, InterruptPolicy.resolve("off", true, true))
    }

    @Test
    fun onlyAutoPausesInNoiseAndOnlyOffSilencesTheWakePhrase() {
        assertTrue(InterruptPolicy.pausesInNoise(Mode.AUTO))
        assertFalse(InterruptPolicy.pausesInNoise(Mode.TALK))
        assertTrue(InterruptPolicy.talkOverArmed(Mode.AUTO) && InterruptPolicy.talkOverArmed(Mode.TALK))
        assertFalse(InterruptPolicy.talkOverArmed(Mode.WAKE) || InterruptPolicy.talkOverArmed(Mode.OFF))
    }

    @Test
    fun aShortBurstIsJudgedOnceItGoesQuiet() {
        // "stop": loud for 0.2 s after the trigger, then quiet.
        assertEquals(TalkOverConfirm.Burst.WAIT, TalkOverConfirm.burst(300, 200))
        assertEquals(TalkOverConfirm.Burst.SHORT, TalkOverConfirm.burst(400, 200))
        // Still loud at 0.6 s: not judged yet.
        assertEquals(TalkOverConfirm.Burst.WAIT, TalkOverConfirm.burst(650, 600))
        assertEquals(TalkOverConfirm.Burst.SHORT, TalkOverConfirm.burst(900, 700))
    }

    @Test
    fun speechPastTheCapIsASentenceForTheRecognizer() {
        assertEquals(TalkOverConfirm.Burst.LONG, TalkOverConfirm.burst(800, 800))
        assertEquals(TalkOverConfirm.Burst.LONG, TalkOverConfirm.burst(2_000, 750))
    }

    @Test
    fun theBurstAlwaysEnds() {
        // Past cap + quiet, every last-voice time gives a verdict.
        for (v in 0L..TalkOverConfirm.SHORT_BURST_MS + 50 step 10)
            assertTrue(TalkOverConfirm.burst(TalkOverConfirm.SHORT_BURST_MS + TalkOverConfirm.QUIET_MS, v) != TalkOverConfirm.Burst.WAIT)
    }

    @Test
    fun aShortBurstIsAStopTheWakePhraseOrNoise() {
        assertEquals(TalkOverConfirm.BurstEnd.STOP, TalkOverConfirm.shortEnd("stop", "hey_isaac"))
        assertEquals(TalkOverConfirm.BurstEnd.WAKE, TalkOverConfirm.shortEnd("hey_isaac", "hey_isaac"))
        assertEquals(TalkOverConfirm.BurstEnd.NOISE, TalkOverConfirm.shortEnd("", "hey_isaac"))
        assertEquals(TalkOverConfirm.BurstEnd.NOISE, TalkOverConfirm.shortEnd("lap", "hey_isaac"))
    }

    @Test
    fun wordsAfterTheSendAreKeptUntilTheReplyStarts() {
        // 2026-11-12 12:57:49: "Have the raw images" came 3.4 s after the send, with no reply text yet.
        assertTrue(TalkOverConfirm.keepAfterSend("Have the raw images", replyStarted = false, streaming = true))
        assertFalse(TalkOverConfirm.keepAfterSend("Have the raw images", replyStarted = true, streaming = true))
        assertFalse(TalkOverConfirm.keepAfterSend("Have the raw images", replyStarted = false, streaming = false))
        assertFalse(TalkOverConfirm.keepAfterSend("  ", replyStarted = false, streaming = true))  // the 2026-10-24 stray blank
        assertFalse(TalkOverConfirm.keepAfterSend("the", replyStarted = false, streaming = true))
    }
}

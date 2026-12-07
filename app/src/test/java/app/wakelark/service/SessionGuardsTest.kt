package app.wakelark.service

import app.wakelark.audio.AudioFocusPolicy
import app.wakelark.audio.CallInterrupt
import app.wakelark.audio.CueTiming
import app.wakelark.button.VoiceButtonAction
import app.wakelark.texts.QuestionReprompt

import app.wakelark.calls.CallFlow
import app.wakelark.texts.TextReplyFlow.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionGuardsTest {
    // DF#2: a 505 ms end tone must keep the headset for longer than the tone.
    @Test
    fun theHeadsetOutlivesTheCue() {
        assertEquals(705L, CueTiming.releaseAfterMs(505))
        assertEquals(850L, CueTiming.releaseAfterMs(650))
        assertEquals(0L, CueTiming.releaseAfterMs(0))
        assertEquals(0L, CueTiming.releaseAfterMs(-1))
    }

    // DF#7a: a Settings save in the middle of a listen must not destroy the recognizer.
    @Test
    fun theRecognizerIsRebuiltOnlyWhenNothingIsUsingIt() {
        assertTrue(SttReloadPolicy.reloadNow(manualMicActive = false, voiceActive = false))
        assertFalse(SttReloadPolicy.reloadNow(manualMicActive = false, voiceActive = true))
        assertFalse(SttReloadPolicy.reloadNow(manualMicActive = true, voiceActive = false))
        assertFalse(SttReloadPolicy.reloadNow(manualMicActive = true, voiceActive = true))
    }

    @Test
    fun aStuckConversationIsNoticedAfterTwentySeconds() {
        val idle = StuckListen.idleNow(voiceActive = true, listening = false, speaking = false, turnInFlight = false, startingUp = false)
        assertTrue(idle)
        var since = StuckListen.track(idle, 0L, now = 1_000L)
        assertEquals(1_000L, since)
        since = StuckListen.track(idle, since, now = 15_000L)
        assertEquals(1_000L, since)
        assertFalse(StuckListen.stuck(since, now = 20_999L))
        assertTrue(StuckListen.stuck(since, now = 21_000L))
        // Anything happening resets the clock.
        assertEquals(0L, StuckListen.track(false, since, now = 22_000L))
        assertFalse(StuckListen.stuck(0L, now = 99_000L))
    }

    @Test
    fun onlyAnIdleOpenConversationCountsAsStuck() {
        fun idle(v: Boolean = true, l: Boolean = false, s: Boolean = false, t: Boolean = false, u: Boolean = false) =
            StuckListen.idleNow(v, l, s, t, u)
        assertFalse(idle(v = false))   // waiting on the wake word is normal
        assertFalse(idle(l = true))    // listening
        assertFalse(idle(s = true))    // speaking
        assertFalse(idle(t = true))    // waiting on the server for up to the API timeout
        assertFalse(idle(u = true))    // the recognizer is still starting (it has its own watchdog)
    }

    // DF#7b: speech that began 230 ms before the deadline got the window closed on it.
    @Test
    fun speechAtTheDeadlineGetsOneExtension() {
        val now = 100_000L
        assertEquals(2_500L, FollowUpExtension.extendMs(now, speechBeganMs = now - 230, wordsComing = false, extendedOnce = false))
        assertEquals(2_500L, FollowUpExtension.extendMs(now, speechBeganMs = 0, wordsComing = true, extendedOnce = false))
        // Once only.
        assertEquals(0L, FollowUpExtension.extendMs(now, now - 230, wordsComing = true, extendedOnce = true))
        // Nobody spoke, or the speech was long ago (the echo of our own cue at the window start).
        assertEquals(0L, FollowUpExtension.extendMs(now, speechBeganMs = 0, wordsComing = false, extendedOnce = false))
        assertEquals(0L, FollowUpExtension.extendMs(now, speechBeganMs = now - 14_000, wordsComing = false, extendedOnce = false))
        // A stamp from the future (clock mix-up) is ignored.
        assertEquals(0L, FollowUpExtension.extendMs(now, speechBeganMs = now + 5, wordsComing = false, extendedOnce = false))
    }

    @Test
    fun theVoiceButtonCancelsWhileThinkingOrListening() {
        assertEquals(VoiceButtonAction.START, VoiceButtonAction.decide(voiceActive = false, thinking = false, speaking = false))
        // Request sent, nothing back yet: cancel and drop it.
        assertEquals(VoiceButtonAction.CANCEL, VoiceButtonAction.decide(true, thinking = true, speaking = false))
        // Even if the "Still working" line is being said.
        assertEquals(VoiceButtonAction.CANCEL, VoiceButtonAction.decide(true, thinking = true, speaking = true))
        // Listening.
        assertEquals(VoiceButtonAction.CANCEL, VoiceButtonAction.decide(true, thinking = false, speaking = false))
        // A reply being spoken is interrupted as before.
        assertEquals(VoiceButtonAction.INTERRUPT_SPEECH, VoiceButtonAction.decide(true, thinking = false, speaking = true))
    }

    @Test
    fun threeFailuresInARowEndTheSession() {
        val s = ErrorStreak()
        assertFalse(s.miss())
        assertFalse(s.miss())
        assertTrue(s.miss())
        assertEquals(3, s.count)
        s.reset()
        assertEquals(0, s.count)
        assertFalse(s.miss())
    }

    @Test
    fun aTurnThatWorkedBreaksTheStreak() {
        val s = ErrorStreak()
        s.miss(); s.miss()
        val carried = s.count
        s.reset()            // a new utterance was heard
        s.restore(carried)   // ...and it went to the server, whose outcome decides
        assertEquals(2, s.count)
        s.reset()            // the reply started
        assertFalse(s.miss())
    }

    @Test
    fun aQuestionIsRestatedShortThenTheAnswersAreOffered() {
        assertEquals("Read it?", QuestionReprompt.line(State.OFFERED, 0))
        assertEquals("Reply?", QuestionReprompt.line(State.READ, 0))
        assertEquals("What should I say?", QuestionReprompt.line(State.DICTATING, 0))
        assertEquals("Say yes to hear it, or no to skip it.", QuestionReprompt.line(State.OFFERED, 1))
        assertEquals("Say yes to reply, or no to skip.", QuestionReprompt.line(State.READ, 1))
        assertEquals("Say your message, or say cancel.", QuestionReprompt.line(State.DICTATING, 1))
        // A third silence gives up.
        for (st in State.entries) assertNull(QuestionReprompt.line(st, 2))
        // No open question: nothing to restate.
        assertNull(QuestionReprompt.line(State.IDLE, 0))
        assertNull(QuestionReprompt.line(State.IDLE, 1))
        // No apology in the restatement (one "Sorry" per episode is spent elsewhere).
        for (st in State.entries) for (m in 0..1) assertFalse(QuestionReprompt.line(st, m).orEmpty().contains("Sorry"))
    }

    @Test
    fun aCallStartingMidConversationEndsIt() {
        assertTrue(CallInterrupt.shouldAbort(voiceActive = true, inCall = true, exempt = false))
        assertFalse(CallInterrupt.shouldAbort(voiceActive = false, inCall = true, exempt = false))
        assertFalse(CallInterrupt.shouldAbort(voiceActive = true, inCall = false, exempt = false))
        // The app announcing "Call from ..." runs while the phone rings.
        assertFalse(CallInterrupt.shouldAbort(voiceActive = true, inCall = true, exempt = true))
    }

    @Test
    fun aDeniedFocusRequestIsActedOnOnlyDuringACall() {
        assertEquals(AudioFocusPolicy.Verdict.PROCEED, AudioFocusPolicy.decide(1, inCall = false))
        assertEquals(AudioFocusPolicy.Verdict.PROCEED, AudioFocusPolicy.decide(1, inCall = true))
        assertEquals(AudioFocusPolicy.Verdict.ABORT_FOR_CALL, AudioFocusPolicy.decide(0, inCall = true))
        assertEquals(AudioFocusPolicy.Verdict.ABORT_FOR_CALL, AudioFocusPolicy.decide(2, inCall = true))
        assertEquals(AudioFocusPolicy.Verdict.PROCEED_WITHOUT_FOCUS, AudioFocusPolicy.decide(0, inCall = false))
    }

    @Test
    fun aSilentWhichOneIsRestatedThenTheValidAnswersAreOffered() {
        val two = listOf("Natalie Smith", "Natalie Jones")
        assertEquals("Natalie Smith or Natalie Jones?", QuestionReprompt.callLine(CallFlow.State.CHOOSING, 0, two))
        assertEquals("Say the first one or the second one, or say cancel.", QuestionReprompt.callLine(CallFlow.State.CHOOSING, 1, two))
        val three = two + "Natalie Park"
        assertEquals("Natalie Smith, Natalie Jones or Natalie Park?", QuestionReprompt.callLine(CallFlow.State.CHOOSING, 0, three))
        assertEquals("Say the first one, the second one or the third one, or say cancel.", QuestionReprompt.callLine(CallFlow.State.CHOOSING, 1, three))
        // A third silence gives up, for every state.
        for (st in CallFlow.State.entries) assertNull(QuestionReprompt.callLine(st, 2, three))
    }

    @Test
    fun theOtherCallQuestionsGetTheSameTwoSteps() {
        assertEquals("What should I say?", QuestionReprompt.callLine(CallFlow.State.DICTATING, 0, emptyList()))
        assertEquals("Say your message, or say cancel.", QuestionReprompt.callLine(CallFlow.State.DICTATING, 1, emptyList()))
        assertEquals("Send it?", QuestionReprompt.callLine(CallFlow.State.CONFIRMING, 0, emptyList()))
        assertEquals("Say yes to send, or no to cancel.", QuestionReprompt.callLine(CallFlow.State.CONFIRMING, 1, emptyList()))
        // Nothing to restate when nothing is open, in the 3 s window, or at a ringing call (silence leaves it ringing).
        for (st in listOf(CallFlow.State.IDLE, CallFlow.State.COUNTDOWN, CallFlow.State.INCOMING)) for (m in 0..1) assertNull(QuestionReprompt.callLine(st, m, emptyList()))
        // A choice with fewer than two names cannot be asked.
        assertNull(QuestionReprompt.callLine(CallFlow.State.CHOOSING, 0, listOf("Natalie Smith")))
        for (st in CallFlow.State.entries) for (m in 0..1) assertFalse(QuestionReprompt.callLine(st, m, listOf("A", "B")).orEmpty().contains("Sorry"))
    }

    @Test
    fun theWakePhraseWhileThinkingDropsTheRequestAndListens() {
        assertEquals(WakeDuringVoice.DROP_REQUEST_AND_LISTEN, WakeDuringVoice.decide(voiceActive = true, listenerArmed = true, thinking = true))
        assertEquals(WakeDuringVoice.CUT_IN_SPEECH, WakeDuringVoice.decide(voiceActive = true, listenerArmed = true, thinking = false))
        // Not armed or no conversation: the existing paths (idle wake, ignore) decide, not this.
        assertEquals(WakeDuringVoice.IGNORE, WakeDuringVoice.decide(voiceActive = true, listenerArmed = false, thinking = true))
        assertEquals(WakeDuringVoice.IGNORE, WakeDuringVoice.decide(voiceActive = false, listenerArmed = true, thinking = true))
    }

    @Test
    fun theListenerRunsDuringTheWaitOnlyUnderTheConditionsOfBargeInOverSpeech() {
        assertTrue(ThinkingListener.shouldArm(onDeviceListener = true, bargeInSetting = true, inCall = false, voiceActive = true))
        assertFalse(ThinkingListener.shouldArm(onDeviceListener = false, bargeInSetting = true, inCall = false, voiceActive = true))
        assertFalse(ThinkingListener.shouldArm(onDeviceListener = true, bargeInSetting = false, inCall = false, voiceActive = true))
        assertFalse(ThinkingListener.shouldArm(onDeviceListener = true, bargeInSetting = true, inCall = true, voiceActive = true))
        assertFalse(ThinkingListener.shouldArm(onDeviceListener = true, bargeInSetting = true, inCall = false, voiceActive = false))
    }

    // Spec section 10: a typed reply is spoken with voice mode on and shown with it off; other turns always speak.
    @Test
    fun aTypedReplyIsSpokenOnlyWithVoiceModeOn() {
        assertTrue(TypedTurn.speaks(typed = true, voiceMode = true))
        assertFalse(TypedTurn.speaks(typed = true, voiceMode = false))
        assertTrue(TypedTurn.speaks(typed = false, voiceMode = false))
        assertTrue(TypedTurn.speaks(typed = false, voiceMode = true))
    }

    // A message typed during a reply waits; several keep their order and blanks are dropped.
    @Test
    fun typedMessagesWaitingBehindAReplyKeepTheirOrder() {
        assertEquals("set a timer", TypedTurn.queue(null, " set a timer "))
        assertEquals("one two", TypedTurn.queue("one", "two"))
        assertEquals("one", TypedTurn.queue("one", "   "))
        assertNull(TypedTurn.queue(null, ""))
    }
}

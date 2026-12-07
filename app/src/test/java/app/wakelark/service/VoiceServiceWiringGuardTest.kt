package app.wakelark.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.wakelark.service.SourceGuard.fn
import app.wakelark.service.SourceGuard.src
import java.io.File

/**
 * Shape guards for the v49 fixes that sit in Android-bound classes with no JVM harness. Each one
 * checks that the line which closed a v48 audit finding is still there, the way StreamCancelGuardTest
 * does for the reconnect loop. The decisions themselves have table tests in their own classes.
 */
class VoiceServiceWiringGuardTest {
    private val vs = src("service/VoiceService.kt")
    private val look = src("camera/LookRunner.kt")

    @Test fun bothAnnouncersStandDownMidFlow() {
        assertTrue(fn(vs, "announceWait").contains("midFlow()"))
        assertTrue(fn(vs, "maybeAnnounce").contains("announceWait()"))
        assertTrue(fn(src("timers/TimerVoice.kt"), "maybeAnnounceTimer").contains("announceWait("))
    }

    @Test fun announcementPostsAreGenerationGuarded() {
        assertTrue(fn(vs, "startAnnouncement").contains("convGen.guard"))
        assertTrue(fn(vs, "maybeAnnounce").contains("startAnnouncement("))
        assertTrue(fn(src("timers/TimerVoice.kt"), "maybeAnnounceTimer").contains("startAnnouncement("))
        assertTrue(fn(src("service/CallVoice.kt"), "announceCall").contains("convGen.guard"))
        assertTrue(fn(vs, "returnToWakeWordListening").contains("convGen.bump()"))
    }

    @Test fun announceCallDecidesBeforeTakingTheHeadset() {
        val body = fn(src("service/CallVoice.kt"), "announceCall")
        assertTrue(body.indexOf("alreadyAnnounced") in 0 until body.indexOf("ConversationAudio.acquire"))
    }

    @Test fun droppedLookAnswerEndsTheTurn() {
        val body = fn(look, "onLookAnswer")
        assertTrue(body.contains("returnToWakeWordListening()"))
    }

    @Test fun cancelEndsTheLookToo() {
        assertTrue(fn(vs, "returnToWakeWordListening").contains("lookJob?.cancel()"))
        assertTrue(fn(look, "runLook").contains("conv.lookJob = service.lifecycleScope.launch"))
    }

    @Test fun wakeIsWarmedOnDetection() {
        assertTrue(fn(vs, "onWakeWordDetected").contains("warmServer(WarmCall.Reason.WAKE)"))
    }

    @Test fun idleSessionCheckRearmsTheWakeListener() {
        assertTrue(fn(vs, "checkSession").contains("checkWakeListener()"))
        assertTrue(fn(vs, "startWakeWordListening").contains("wakeRearm.delayAfterError()"))
    }

    @Test fun speakLocalDropsTheStartChainAndTakesFocus() {
        val body = fn(vs, "speakLocal")
        assertTrue(body.contains("abortPendingSttStart()"))
        assertTrue(body.contains("requestSpeechFocus()"))
        assertTrue(body.contains("textCountdownRunnable"))
    }

    @Test fun flushRemovesTheFollowUpTimerOnceWordsAreActedOn() {
        assertTrue(fn(vs, "flushUtterance").contains("removeCallbacks(followUpNoSpeechRunnable)"))
    }

    @Test fun dropPendingTurnClearsTheTimerHook() {
        assertTrue(fn(vs, "dropPendingTurn").contains("timerAnnouncer.clear()"))
    }

    @Test fun onDestroyStopsItsLoops() {
        val body = fn(vs, "onDestroy")
        assertTrue(body.contains("removeCallbacks(periodicDiagUpload)"))
        assertTrue(body.contains("assistantApi.close()"))
    }

    @Test fun sttStopCancelsADeferredStart() {
        assertTrue(fn(src("stt/AndroidSttEngine.kt"), "stopListening").contains("pendingStartRetry"))
    }

    @Test fun ttsChecksTheSpeakResultAndRegistersOnce() {
        val tts = src("tts/AndroidTtsEngine.kt")
        assertTrue(tts.contains("speakRejected(utteranceId, wasQueued = true)"))
        assertTrue(tts.contains("speakRejected(utteranceId, wasQueued = false)"))
        assertTrue(fn(tts, "registerAudioDeviceCallback").contains("if (audioDeviceCallback != null) return"))
    }

    @Test fun apiClientDoesNotRetryAfterAReplyBegan() {
        val api = src("api/AssistantApiClient.kt")
        assertTrue(api.contains("canRetry = { !deltaSeen }"))
        assertTrue(api.contains("deltaSeen = true"))
    }

    @Test fun returnToWakeWordUsesTheSharedSttAbort() {
        val body = fn(vs, "returnToWakeWordListening")
        assertTrue(body.contains("abortPendingSttStart()"))
        assertFalse(body.contains("removeCallbacks(sttStartRunnable)"))
    }

    @Test fun voiceModeOffClosesAnOpenConversationBeforeStoppingTheVoice() {
        val body = fn(vs, "syncVoiceModeState")
        val close = body.indexOf("if (wasBusy) returnToWakeWordListening()")
        assertTrue("an open conversation is closed when voice mode goes off", close >= 0)
        assertTrue(body.contains("val wasBusy = conv.isVoiceActive || conv.inFollowUp || conv.turnInFlight"))
        assertTrue(body.indexOf("val wasBusy") < body.indexOf("isVoiceActive = false"))
        assertTrue("closed before the TTS stop runs the speaking-done path", close < body.indexOf("ttsEngine.stop()"))
    }

    @Test fun aWakeHeardDuringACallLeavesTheRearmToTheSessionCheck() {
        val body = fn(vs, "onWakeWordDetected")
        assertTrue(body.contains("if (CallState.inCall(this)) {"))
        val inCall = body.sliceAfter("if (CallState.inCall(this)) {").sliceBefore("return")
        assertFalse(inCall.contains("startWakeWordListening"))
    }

    @Test fun bothRepeatedNoiseStopsShareOneHelper() {
        assertTrue(fn(src("service/TalkOver.kt"), "applyBurstEnd").contains("stopFromRepeatedNoise()"))
        val confirm = src("service/TalkOver.kt").sliceAfter("fun onTalkOverVerdict(").sliceBefore("fun stopFromRepeatedNoise(")
        assertTrue(confirm.contains("stopFromRepeatedNoise()"))
        val helper = fn(src("service/TalkOver.kt"), "stopFromRepeatedNoise")
        assertTrue(helper.contains("talkOverJudge.clearNoiseResume()"))
        assertTrue(helper.contains("pauseHeldReply(keepListening = true)"))
    }

    @Test fun theFirstReadyStartsTheFollowUpWindowThroughExtendFollowUp() {
        val body = fn(vs, "onSttReady")
        assertTrue(body.contains("extendFollowUp(followUpWindowMs())"))
        assertFalse(body.contains("postDelayed(followUpNoSpeechRunnable"))
    }

    @Test fun onDestroyUnregistersThePlaybackWatch() {
        assertTrue(fn(vs, "onDestroy").contains("idleLink.stop()"))
        val body = fn(src("service/IdleLinkHold.kt"), "stop")
        assertTrue(body.contains("unregisterAudioPlaybackCallback("))
        assertTrue(body.contains("idlePlaybackCallback = null"))
    }

    @Test fun aCallHoldKeepsOnlyLoggedReplySentencesAndDoesNotLogThemTwice() {
        val body = fn(src("service/CallHold.kt"), "holdForCall")
        assertFalse(body.contains("replyLog.addAll"))
        assertTrue(body.contains("ReplyHold.addBlocked(conv.heldReply, blockedByCall.toList(), conv.replyLog, holdExisted)"))
        val existed = body.indexOf("val holdExisted = conv.replyHeld")
        assertTrue("holdExisted is captured", existed >= 0)
        assertTrue("before holdReply() changes replyHeld", existed < body.indexOf("holdReply()"))
    }
}

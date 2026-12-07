package app.wakelark.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.wakelark.service.SourceGuard.fn
import app.wakelark.service.SourceGuard.src
import java.io.File

/**
 * Shape guards for the v54 round 2 audio, wake and conversation changes that sit in Android-bound code with no JVM
 * harness; the decisions have table tests in MicGuardTest, LinkHoldTest, RecognizerRetryTest, StillWorkingRotationTest
 * and ScreenWakePlanTest.
 */
class MicAndRecognizerGuardTest {
    private val vs = src("service/VoiceService.kt")
    private val kws = src("wakeword/KwsWakeWordEngine.kt")
    private val stt = src("stt/AndroidSttEngine.kt")
    private val ca = src("audio/ConversationAudio.kt")

    @Test fun theMicGuardSeesTheChunkBeforeTheDeadMicSkip() {
        val feed = kws.indexOf("micGuard.add(")
        val skip = kws.indexOf("when (dead.add(")
        assertTrue(feed in 1 until skip)
        assertTrue(fn(kws, "micSilentFound").contains("MicGuardState.flag("))
        assertTrue(fn(kws, "micSilentFound").contains("MicGuard.LOG_LINE"))
        assertTrue(fn(kws, "micSilentFound").contains("silentAtMs = now"))
        assertTrue(fn(kws, "refreshDevice").contains("MicGuardState.isSilent("))
        assertTrue(vs.contains("onMicSilent ="))
    }

    @Test fun theConversationRecognizerFollowsTheSameSilentFlag() {
        assertTrue(vs.sliceAfter("ConversationAudio.useDeviceMic =").take(600).contains("MicGuardState.isSilent("))
    }

    @Test fun theWakeRecorderWaitsForTheLinkAndMovesWhenItIsUp() {
        assertTrue(fn(kws, "pinChosenMic").contains("WakeOpenRoute.first("))
        assertTrue(kws.contains("WakeOpenRoute.LOG_MOVE"))
        assertTrue(vs.contains("linkUp ="))
        assertTrue(src("diag/AudioDiagnostics.kt").contains("ScoLink.connected ="))
    }

    @Test fun theLinkStaysUpAfterAConversationUnlessOneStartsAgain() {
        val back = fn(vs, "returnToWakeWordListening")
        assertFalse("the link is no longer dropped on the spot", back.contains("ConversationAudio.release(this)"))
        assertTrue(back.contains("releaseLinkAfterConversation()"))
        assertTrue(fn(src("service/IdleLinkHold.kt"), "releaseLinkAfterConversation").contains("LinkHold.lingerMs("))
        assertTrue(fn(ca, "acquire").startsWith("fun acquire(context: Context, why: String = \"the conversation\") {\n        cancelLinger()"))
        assertTrue(fn(ca, "release").contains("cancelLinger()"))
    }

    @Test fun aRouteChangeLengthensTheEndOfSpeechWaitAndAFinishedResultCanBeJoined() {
        assertTrue(stt.contains("RouteSettle.graceBonusMs("))
        assertTrue(vs.contains("RouteSettle.joinWaitMs("))
        assertTrue(vs.contains("RouteSettle.mark("))
        assertTrue(ca.contains("RouteSettle.mark("))
    }

    @Test fun recognizerErrorsAreRetriedAndOpeningASettingKeepsTheWindowOpen() {
        assertTrue(fn(stt, "onError").contains("RecognizerRetry.next("))
        assertTrue(vs.contains("sinceOwnActionMs ="))
        // v68: the open-then-listen step is shared by settings and screens (sayThenOpen).
        assertTrue(fn(src("settings/SettingsVoice.kt"), "runOpenSetting").contains("sayThenOpen("))
        val open = fn(vs, "sayThenOpen")
        assertFalse("opening a setting does not end the conversation", open.contains("endConversation()\n            if (canOpen)"))
        // With Keep listening off the window closes unless the line asked something (startFollowUpListening's afterReply gate).
        assertTrue(open.contains("startFollowUpListening(afterReply = true)"))
        assertTrue(fn(vs, "startFollowUpListening").contains("KeepListening.reopenAfterReply("))
    }

    @Test fun theFillerLineRotatesAndTheScreenshotWakesTheScreen() {
        assertTrue(src("service/ProcessingTick.kt").contains("SlowReplyCue.stillWorkingLine(settingsManager.getCueMode(), stillWorkingRotation)"))
        val shot = fn(src("screenshot/ScreenshotRunner.kt"), "runScreenshotCommand")
        assertTrue(shot.contains("ScreenWake.plan(service)"))
        assertTrue(shot.contains("ScreenWakePlan.Plan.Locked"))
    }

    /** Owner 2026-11-30: a question and its answer stay together; announcements wait until the thread closes. */
    @Test fun announcementsWaitForAnOpenQuestionAndTheCarryOnComesFirst() {
        assertTrue(fn(vs, "announceWait").contains("midFlow() || threadOpen()"))
        val open = fn(vs, "threadOpen")
        listOf("replyAsked", "carryOnOffered", "carryOnAfterConversation", "Interruptions.Reason.CALL").forEach { assertTrue(it, open.contains(it)) }
        assertTrue(vs.contains("replyAsked = KeepListening.asksQuestion(ttsEngine.lastLine)\n"))
        val ask = fn(src("service/CallHold.kt"), "askCarryOn")
        assertFalse(ask.contains("isVoiceActive || host.maybeAnnounce()"))
    }
}

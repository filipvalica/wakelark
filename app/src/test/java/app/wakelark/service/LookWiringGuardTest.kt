package app.wakelark.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.wakelark.service.SourceGuard.fn
import app.wakelark.service.SourceGuard.src
import java.io.File

/** Shape guards for the v53 look-answer wiring that sits in Android-bound classes with no JVM harness. */
class LookWiringGuardTest {
    private val look = src("camera/LookRunner.kt")

    @Test fun theChatGetsTheDetailAndOnlySayIsSpoken() {
        val body = fn(look, "onLookAnswer")
        assertTrue(body.contains("appendAssistantMessage(a.chatText)"))
        assertTrue(body.contains("speakLocal(a.spokenText)"))
        assertFalse(body.contains("speakLocal(a.chatText)"))
        assertFalse(body.contains("speakLocal(a.detail)"))
    }

    @Test fun aBurstLookSendsAllItsFramesInOneCall() {
        val body = fn(look, "lookOnce")
        assertTrue(body.contains("\"images\""))
        assertTrue(body.contains("else 1 + out.more.size"))
        assertTrue(fn(look, "runLook").contains("LookBurst.plan(t.text)"))
        assertTrue(fn(look, "captureLookFrames").contains("source.burst(plan.config)"))
    }

    @Test fun thePanCueIsAPreparedPhraseAndPlaysThroughTheCueChannel() {
        assertTrue(app.wakelark.audio.SpokenCues.PHRASES.containsKey(app.wakelark.camera.LookBurst.CUE_KEY))
        // v54 round 2: the cue moved from runLook into burstCueIn, played right before the capture window opens.
        assertTrue(fn(look, "burstCueIn").contains("playStateCue(LookBurst.CUE_KEY"))
        assertTrue(fn(look, "captureLookFrames").contains("burstCueIn()"))
        assertFalse(fn(look, "runLook").contains("speakLocal(\"Pan"))
    }

    @Test fun trackedBoxesKeepTheirRoleAndFrame() {
        assertTrue(src("camera/CameraActivity.kt").contains("o.copy(box = Box("))
    }

    @Test fun noEmDashesInTheNewUserFacingStrings() {
        assertFalse(src("camera/BoxStyle.kt").contains('—'))
        assertFalse(File("src/main/res/values/strings.xml").readText().lines().first { it.contains("camera_frozen_badge_burst") }.contains('—'))
    }

    @Test fun screenlessBurstRidesTheSameAssistantTurnAsTheSinglePhoto() {
        val body = fn(src("camera/PhotoRunner.kt"), "runBurstPhoto")
        assertTrue(fn(src("camera/PhotoRunner.kt"), "runPhotoCommand").contains("PhotoBurst.plan(cmd, text)"))
        assertTrue(body.contains("PendingAttachments.addBitmap(f, uri, app.wakelark.util.PendingAttachments.MAX_BURST)"))
        assertTrue(body.contains("sendToAssistantAndSpeak(text)"))
        assertFalse(body.contains("assistantApi.look"))
        assertTrue(body.contains("runPhotoCommand(text, cmd, singleOnly = true)"))
    }

    @Test fun oneShotLookAnswersShowTheirDetailInTheChatOnly() {
        val body = fn(look, "runTargetLook")
        assertTrue(body.contains("targetDetail"))
        assertTrue(body.contains("speakLocal(say ?: \"\")"))
    }
}

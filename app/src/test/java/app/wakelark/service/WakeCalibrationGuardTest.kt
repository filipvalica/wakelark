package app.wakelark.service

import org.junit.Assert.assertTrue
import org.junit.Test
import app.wakelark.service.SourceGuard.fn
import app.wakelark.service.SourceGuard.src
import java.io.File

/**
 * Shape guards for the v52 wake changes that sit in Android-bound code with no JVM harness; the decisions
 * have table tests in their own classes (WakeMicChoice, WakeGainBook, MissCapture, WakeCalibration).
 */
class WakeCalibrationGuardTest {
    private val vs = src("service/VoiceService.kt")
    private val kws = src("wakeword/KwsWakeWordEngine.kt")

    @Test fun everyArmLogsWhichMicItGotAndTheGainItStartedAt() {
        val open = fn(kws, "openMic")
        assertTrue(open.contains("WakeMicChoice.armLine("))
        assertTrue(open.contains("rec.routedDevice"))
        val pin = open.indexOf("repin(rec)")
        assertTrue("repin(rec) missing", pin >= 0)
        assertTrue("the pin is requested before recording starts", pin < open.indexOf("rec.startRecording()"))
        val loop = fn(kws, "loop")
        assertTrue(loop.contains("gains.armLine("))
        assertTrue(loop.contains("WakeGain(start.gainDb)"))
    }

    @Test fun theGainIsRememberedWhenAnArmEndsForAnyReason() {
        val loop = fn(kws, "loop")
        assertTrue(loop.sliceAfter("} finally {").contains("gains.remember("))
    }

    @Test fun aLateLoopCannotTouchTheArmThatReplacedIt() {
        val loop = fn(kws, "loop")
        val fin = loop.sliceAfter("} finally {")
        assertTrue("the status is cleared only for a live arm", fin.contains("if (arm.live(gen)) LiveStatus.clearListener()"))
        // The gain being learned is local to the loop, so a newer arm's key and counter are never read or reset here.
        assertTrue(loop.contains("var armGainKey = \"\""))
        assertTrue(!kws.contains("private var armGainKey"))
        assertTrue("stop() clears the status itself", fn(kws, "stopInternal").contains("LiveStatus.clearListener()"))
    }

    @Test fun theCalibrationHookSitsBeforePhoneCommandsAndTheIdleArm() {
        assertTrue(vs.contains("WakeCalibrateCommand.matches(parseText)"))
        assertTrue(vs.indexOf("WakeCalibrateCommand.matches(parseText)") < vs.indexOf("var claim = CommandClaim.of(parseText"))
        assertTrue(fn(vs, "startWakeWordListening").contains("wakeCalibration.onIdleArm()"))
        assertTrue(vs.contains("ACTION_CALIBRATE_WAKE ->"))
    }

    @Test fun aCalibrationTryDoesNotStartAConversation() {
        val loop = fn(kws, "loop")
        val detect = loop.indexOf("Wake phrase detected on-device")
        val calibrate = loop.indexOf("calNow.onDetection(")
        val fire = loop.indexOf("onDetected?.invoke()")
        assertTrue(detect in 0 until calibrate && calibrate < fire)
    }

    @Test fun missesAreOnlyFiledFromThePlainWakeMic() {
        val loop = fn(kws, "loop")
        assertTrue(loop.contains("audioSource == MediaRecorder.AudioSource.VOICE_RECOGNITION && onSpeech == null"))
        assertTrue(loop.contains("\"miss\""))
    }
}

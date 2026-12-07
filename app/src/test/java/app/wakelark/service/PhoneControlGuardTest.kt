package app.wakelark.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.wakelark.service.SourceGuard.fn
import app.wakelark.service.SourceGuard.src
import java.io.File

/**
 * Shape guards for the v52 conversation fixes that sit in VoiceService, which has no JVM harness. The decisions
 * have table tests (ConversationRulesTest, KeepListeningTest, DirectiveLogTest); these check the wiring is still there.
 */
class PhoneControlGuardTest {
    private val vs = src("service/VoiceService.kt")

    @Test fun phoneControlToneBranchKeepsListeningWithADoneSound() {
        val body = fn(vs, "runPhoneControl")
        assertTrue(body.contains("PhoneControlEnd.next("))
        assertTrue(body.contains("endOrKeepListening()"))
        assertTrue(body.contains("PhoneControlEnd.DONE_CUE"))
        assertFalse("the listening cue must not be the done sound", body.contains("R.raw.ack_tone"))
    }

    @Test fun screenshotSuccessWritesItsResultLine() {
        val body = fn(src("screenshot/ScreenshotRunner.kt"), "runScreenshotCommand")
        val shot = body.indexOf("Result.Shot")
        assertTrue(body.indexOf("host.finishDirective(\"Sent the screenshot", shot) in shot until body.indexOf("sendToAssistantAndSpeak", shot))
    }

    @Test fun openSettingAddsEachChatLineOnceAndNeverTheDirectiveAsAUserLine() {
        val body = fn(src("settings/SettingsVoice.kt"), "runOpenSetting")
        assertFalse(body.contains("appendAssistantMessage"))
        assertTrue(body.contains("if (!fromAssistant) host.userLine(text)"))
        assertTrue(fn(vs, "userLine").contains("turnFromDirective"))
    }

    @Test fun declinedTextConsultsKeepListeningBeforeCancelling() {
        assertTrue(vs.contains("TextDeclineEnd.next("))
        assertTrue(fn(vs, "cancelToneThenKeepListening").contains("endOrKeepListening()"))
    }

    @Test fun endPhraseIsHonouredInAnyFollowUpAndSaysSo() {
        assertTrue(vs.contains("KeepListening.closesWindow(conv.inFollowUp, directive, forParsing(text))"))
        assertTrue(vs.contains("speakLocal(KeepListening.END_LINE)"))
    }

    @Test fun playResultIsLoggedOnlyAfterTheCheck() {
        val ac = src("play/AppCommands.kt")
        assertTrue(ac.contains("host.holdResult()"))
        assertTrue(ac.contains("host.playResult("))
        assertTrue(vs.contains("directiveLog.release(said, ok)"))
        val fallback = src("play/PlayWatch.kt").sliceAfter("PlayVerify.Step.FALLBACK_INTENT ->").sliceBefore("PlayVerify.Step.WRONG_ITEM")
        assertFalse("the fallback for a search never sends a bare play", fallback.contains("sendPlay"))
    }

    @Test fun voiceAlarmsStayInWakelarkAndTheOldQueueIsMigrated() {
        // v58: no hand-over to the Clock app any more (Android cannot delete a Clock alarm).
        assertFalse(src("ui/MainActivity.kt").contains("ClockSync"))
        val runner = src("alarms/AlarmRunner.kt")
        assertFalse(runner.contains("ACTION_SET_ALARM") || runner.contains("ACTION_DISMISS_ALARM") || runner.contains("ClockSync.queue"))
        assertTrue(runner.contains("alarm = true"))
        assertFalse(src("alarms/ClockSync.kt").contains("startActivity"))
        assertTrue(src("WakelarkApp.kt").contains("ClockSync.migrate(this)"))
    }
}

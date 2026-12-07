package app.wakelark.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.wakelark.service.SourceGuard.fn
import app.wakelark.service.SourceGuard.src
import java.io.File

/**
 * Shape guards for the v54 wake changes that sit in Android-bound code with no JVM harness; the decisions have table
 * tests in their own classes (MicRule, WakeMicChoice, DeviceBook, MicPick, SelfWakeGuard, WakeLockPolicy, RouteStatus).
 */
class WakeListenerWiringGuardTest {
    private fun res(path: String) = File("src/main/res/$path").readText()
    private val vs = src("service/VoiceService.kt")
    private val kws = src("wakeword/KwsWakeWordEngine.kt")

    @Test fun theV52TalkOverExceptionAndTheHiddenPinRuleAreGone() {
        val mic = src("audio/WakeMicChoice.kt")
        assertFalse(mic.contains("talkOverArmed"))
        assertFalse(mic.contains("scoHeld"))
        assertFalse(kws.contains("talkOverArmed ="))
        assertFalse("the re-pin check no longer depends on whether the conversation holds the link", kws.contains("!app.wakelark.audio.ConversationAudio.holding"))
    }

    @Test fun oneMicChoiceFeedsTheWakeListenerAndTheConversationRecognizer() {
        assertTrue(fn(kws, "pinChosenMic").contains("refreshDevice()"))
        assertTrue(fn(kws, "pinChosenMic").contains("decision.mic"))
        assertTrue(fn(kws, "refreshDevice").contains("devices.decide("))
        val ca = src("audio/ConversationAudio.kt")
        assertTrue(fn(ca, "acquire").contains("useDeviceMic?.invoke() == false"))
        assertTrue(vs.contains("ConversationAudio.useDeviceMic ="))
        assertTrue(vs.sliceAfter("ConversationAudio.useDeviceMic =").take(400).contains(".decide("))
    }

    @Test fun everyArmStartsWithFreshNoiseStateAndTheDevicesThresholds() {
        val loop = fn(kws, "loop")
        assertTrue(loop.contains("noise = NoiseLevel(tuning.noiseHighDb)"))
        assertTrue(loop.contains("TalkOverGate(tuning.minDb, tuning.aboveFloorDb)"))
        assertTrue("fresh state is set before the first chunk is read", loop.indexOf("noise = NoiseLevel(") < loop.indexOf("rec!!.read(pcm"))
    }

    @Test fun theRouteIsReadAgainAndTheDevicesGainFollowsIt() {
        val loop = fn(kws, "loop")
        assertTrue(loop.contains("REREAD_AT_1") && loop.contains("REREAD_AT_2") && loop.contains("rereadRequested"))
        val changed = loop.sliceAfter("if (routeKeyChanged) {")
        assertTrue(changed.take(900).contains("refreshDevice()"))
        assertTrue(changed.take(900).contains("gain.reset(start.gainDb)"))
        assertTrue(vs.contains("it.rereadRoute()"))
    }

    @Test fun aWakeDetectionWhileTheReplyIsSayingThePhraseIsIgnoredAndTheListenerKeepsRunning() {
        val loop = fn(kws, "loop")
        val guard = loop.indexOf("selfWake?.invoke(now) == true")
        assertTrue(guard > 0)
        assertTrue(loop.substring(guard).take(400).contains("continue"))
        assertTrue("after the calibration check, before the conversation starts", guard < loop.indexOf("onDetected?.invoke()"))
        assertTrue(src("tts/AndroidTtsEngine.kt").contains("selfWake.started("))
        assertTrue(vs.contains("selfWake = { now -> t.selfWake.blocks(now) }"))
    }

    @Test fun aWakePhraseInAFollowUpWindowIsAFreshWakeNotACommand() {
        val flush = fn(vs, "flushUtterance")
        assertTrue(flush.contains("WakePhraseText.afterPhrase("))
        assertTrue("checked before the stop words and the media commands see the text", flush.indexOf("afterPhrase(") < flush.indexOf("KeepListening.closesWindow"))
        assertTrue(flush.contains("the wake phrase was heard"))
    }

    @Test fun theWakeLockIsRenewedNotCappedAt10HoursAndTheChargerRuleStays() {
        val holds = src("service/PowerHolds.kt")
        val acquire = fn(holds, "acquireWakeLock")
        assertTrue(acquire.contains("acquire(WakeLockPolicy.LEASE_MS)"))
        assertFalse(acquire.contains("10 * 60 * 60 * 1000L)"))
        assertTrue(holds.contains("WakeLockPolicy.onTick("))
        assertTrue(vs.contains("Power connected"))
        assertTrue(holds.contains("AppLogger.i(TAG, WakeLockPolicy.logLine("))
    }

    @Test fun calibrationMeasuresBothMicsAndPicksOne() {
        val run = src("service/WakeCalibrationRun.kt")
        assertTrue(run.contains("listOf(Mic.DEVICE, Mic.PHONE)"))
        assertTrue(run.contains("MicPick.pick("))
        assertTrue(run.contains("noiseFloorDb = chosen.floorDb"))
        assertTrue(run.contains("calibratedMic"))
        assertTrue(kws.contains("micForce"))
    }

    @Test fun theDeviceLogOffersCalibrationOnlyByNotificationNeverBySpeech() {
        val t = src("service/DeviceTracker.kt")
        assertTrue(t.contains("NotificationCompat.Builder"))
        assertFalse(t.contains("speak"))
        assertFalse(t.contains("sayLocal"))
        assertTrue(vs.contains("deviceTracker.onDevicesChanged()"))
    }

    @Test fun theTwoGlobalSettingsAreGoneFromThePageAndTheCatalogAndTheDevicesRowIsThere() {
        val layout = res("layout/settings_page_wake.xml")
        assertFalse(layout.contains("row_mic_gain"))
        assertFalse(layout.contains("radio_wake_filter"))
        assertTrue(layout.contains("@+id/row_devices"))
        val catalog = src("settings/SettingsCatalog.kt")
        assertFalse(catalog.contains("row(\"mic_gain\""))
        assertFalse(catalog.contains("row(\"wake_filter\""))
        assertTrue(catalog.contains("row(\"devices\""))
        val sa = src("settings/SettingsActivity.kt")
        assertFalse(sa.contains("sliderMicGain"))
        assertFalse(sa.contains("radioWakeFilter"))
        assertTrue(File("src/main/AndroidManifest.xml").readText().contains(".settings.DevicesActivity"))
    }

    @Test fun theHeaderBadgeCarriesTheLiveMicAndTheLimits() {
        val b = src("ui/AudioRouteBadge.kt")
        assertTrue(b.contains("RouteStatus.line("))
        assertTrue(b.contains("LiveStatus.mic"))
        assertTrue(kws.contains("LiveStatus.noisy = high"))
        assertTrue(kws.contains("LiveStatus.talkOverPaused"))
    }

    @Test fun deviceWordsHaveNoEmDashes() {
        assertFalse(res("values/strings_devices.xml").contains('—'))
        assertFalse(src("settings/DevicesActivity.kt").contains('—'))
        assertFalse(src("wakeword/MicPick.kt").contains('—'))
    }

    @Test fun aStopHeardOverAReplyBeforeTheTalkOverTriggerStopsIt() {
        // 2026-11-26 18:17:48: "Keyword detected on-device: 'stop'" went to a handler that only knew "lap", so the reply ran on.
        val arm = fn(src("service/BargeIn.kt"), "armBargeIn")
        assertTrue(arm.contains("kws.onKeyword ="))
        assertTrue(arm.sliceAfterLast("kws.onKeyword =").take(200).contains("TalkOverConfirm.STOP_TAG"))
        val stop = fn(src("service/TalkOver.kt"), "onStopKeyword")
        assertTrue(stop.contains("onBargeIn("))
        assertTrue("the verdict is STOP, so the reply is paused as a judged \"stop\" is", stop.contains("talkOverJudge.onBurst(TalkOverConfirm.BurstEnd.STOP)"))
        assertTrue("a barge-in without talk-over keeps no stop handler", arm.contains("kws.onKeyword = null"))
    }

    @Test fun anAssistantAskedMediaCommandIsSpoken() {
        val run = fn(vs, "runMediaCommand")
        assertTrue(run.contains("spoken"))
        assertTrue(run.contains("sayLocal(cmd.reply)"))
        assertTrue(vs.contains("runMediaCommand(text, c.cmd, spoken = directive)"))
    }
}

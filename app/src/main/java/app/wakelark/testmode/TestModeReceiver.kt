package app.wakelark.testmode

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.wakelark.timers.TimerManager
import app.wakelark.R
import app.wakelark.api.Profiles
import app.wakelark.api.Tasks
import app.wakelark.service.VoiceService
import app.wakelark.settings.SettingsManager
import app.wakelark.ui.ChatHistoryManager
import app.wakelark.ui.VoiceSessionState
import app.wakelark.util.AppLogger
import app.wakelark.util.BuildInfo

/**
 * The adb door to test mode. The manifest requires the DUMP permission to send to it: the adb shell holds it,
 * ordinary apps cannot get it, and there is no intent filter, so only an explicit component reaches it. Nothing
 * in the app's screens can send this. The answer is the one-line JSON readout, as the broadcast's result data
 * (`adb shell am broadcast` prints it as data="...").
 */
class TestModeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val cmd = TestModeCommand.parse(intent.getStringExtra(TestModeCommand.EXTRA_CMD), intent.getStringExtra(TestModeCommand.EXTRA_RUN), intent.getStringExtra(TestModeCommand.EXTRA_ARG))
        val app = context.applicationContext
        // Read before goAsync(): on the worker thread this is always false.
        val ordered = isOrderedBroadcast
        val pending = goAsync()
        Thread {
            var json = ""
            try { json = run(app, cmd) } catch (e: Exception) {
                AppLogger.w(TAG, "command failed: ${e.javaClass.simpleName}")
                json = readout(app, "failed: ${e.javaClass.simpleName}").toJson()
            } finally {
                try { if (ordered) { pending.resultCode = 0; pending.resultData = json } } finally { pending.finish() }
            }
        }.start()
    }

    private fun run(app: Context, cmd: TestModeCommand): String {
        if (cmd is TestModeCommand.Invalid) return readout(app, cmd.reason).toJson()
        if (cmd.needsTestMode && TestMode.runId() == null) return readout(app, "test mode is off; send on first").toJson()
        val s = SettingsManager.getInstance(app)
        when (cmd) {
            is TestModeCommand.On -> TestMode.on(app, cmd.runId)
            TestModeCommand.Off -> TestMode.off()
            TestModeCommand.NewConversation -> {
                // What Settings does for a new session: forget the conversation id and the chat; the next message starts afresh.
                // In test mode that is the test chat, and the owner's conversation id is held aside (TestMode.on).
                s.clearSessionForNewConversation()
                ChatHistoryManager(app).clear()
                AppLogger.i(TAG, "New conversation (adb) run=${TestMode.runId()}")
                TestMode.changed()
            }
            is TestModeCommand.VoiceMode -> {
                // The same two steps the voice mode button takes: store it, tell the service.
                s.setVoiceModeEnabled(cmd.enabled)
                AppLogger.i(TAG, "Voice mode ${if (cmd.enabled) "on" else "off"} (adb) run=${TestMode.runId()}")
                val i = Intent(app, VoiceService::class.java).setAction(VoiceService.ACTION_VOICE_MODE_CHANGED)
                    .putExtra(VoiceService.EXTRA_VOICE_MODE_ENABLED, cmd.enabled)
                try { app.startService(i) } catch (e: Exception) {
                    try { app.startForegroundService(i) } catch (e2: Exception) { return readout(app, "service not reached: ${e2.javaClass.simpleName}").toJson() }
                }
                TestMode.changed()
            }
            is TestModeCommand.Profile -> {
                // What a tap on the Skills screen does; the next turn carries it as metadata.profile.
                Profiles.select(cmd.name)
                TestMode.changed()
            }
            is TestModeCommand.SetSetting -> {
                s.setForTest(cmd.key, cmd.value)?.let { return readout(app, it).toJson() }
                AppLogger.i(TAG, "Setting ${cmd.key} set (adb) run=${TestMode.runId()}")
                TestMode.changed()
            }
            is TestModeCommand.TasksMode -> {
                Tasks.testMode = cmd.mode
                AppLogger.i(TAG, "Tasks mode set: ${cmd.mode} (adb) run=${TestMode.runId()}")
                TestMode.changed()
            }
            is TestModeCommand.Directive -> {
                AppLogger.i(TAG, "Directive (adb): ${cmd.text.take(60)} run=${TestMode.runId()}")
                val i = Intent(app, VoiceService::class.java).setAction(VoiceService.ACTION_TEST_DIRECTIVE).putExtra(VoiceService.EXTRA_TYPED_TEXT, cmd.text)
                try { app.startService(i) } catch (e: Exception) {
                    try { app.startForegroundService(i) } catch (e2: Exception) { return readout(app, "service not reached: ${e2.javaClass.simpleName}").toJson() }
                }
            }
            TestModeCommand.PrivateOn -> {
                TestMode.privateOn()
                // Said before anything private is read, so whoever is near the desk speaker knows (the owner's condition).
                val i = Intent(app, VoiceService::class.java).setAction(VoiceService.ACTION_TEST_SAY).putExtra(VoiceService.EXTRA_TYPED_TEXT, PRIVATE_LINE)
                try { app.startService(i) } catch (e: Exception) {
                    try { app.startForegroundService(i) } catch (e2: Exception) { return readout(app, "service not reached: ${e2.javaClass.simpleName}").toJson() }
                }
            }
            TestModeCommand.ReplyClipsOn -> TestMode.replyClipsOn()
            TestModeCommand.PlainReplyMicOn -> TestMode.plainReplyMicOn()
            is TestModeCommand.AlarmStop -> {
                val stopped = TimerManager.stopEveryRing(app)
                AppLogger.i(TAG, "alarm ring stopped (adb): $stopped ring notification(s) cancelled run=${TestMode.runId()}")
            }
            is TestModeCommand.Part -> {
                // What a reply carrying [[image: ...]] and [[model: ...]] adds (VoiceService.addAudioCards).
                ChatHistoryManager(app).appendPartCard(app.getString(R.string.part_card_label), cmd.image, cmd.model)
                AppLogger.i(TAG, "Part card${if (cmd.model != null) " with viewer" else ""} (adb) run=${TestMode.runId()}")
                TestMode.changed()
            }
            TestModeCommand.State, is TestModeCommand.Invalid -> Unit
        }
        val out = readout(app, null).toJson()
        AppLogger.i(TAG, "state $out")
        return out
    }

    private fun readout(app: Context, error: String?): TestModeReadout {
        val s = SettingsManager.getInstance(app)
        return TestModeReadout(
            build = BuildInfo.LABEL,
            conversation = s.getPreviousResponseIdOrNull(),
            session = TestModeReadout.sessionName(VoiceSessionState.state.value),
            lastResult = TestMode.lastResult(),
            testMode = TestMode.runId() != null,
            runId = TestMode.runId(),
            voiceMode = s.isVoiceModeEnabled(),
            remainingS = TestMode.remainingMs() / 1000,
            privateSpeaker = TestMode.privateSpeaker,
            replyClips = TestMode.replyClips,
            plainReplyMic = TestMode.plainReplyMic,
            error = error,
        )
    }

    companion object {
        private const val TAG = "TestMode"
        const val PRIVATE_LINE = "Rig test with private replies starting."
    }
}

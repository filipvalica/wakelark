package app.wakelark.settings

import app.wakelark.service.Conversation
import android.content.Context
import android.os.Handler
import app.wakelark.service.PowerHolds
import app.wakelark.util.AppLogger

/**
 * Settings by voice: reply length, "set X to Y" (shown on its screen, then applied) and "open the X setting".
 * The voice service lends it the turn's speech and the open-then-listen step through [Host].
 */
class SettingsVoice(
    private val context: Context,
    private val handler: Handler,
    private val powerHolds: PowerHolds,
    private val conv: Conversation,
    private val host: Host,
) {
    interface Host {
        val settings: SettingsManager
        fun beginResult(kind: String)
        fun userLine(text: String)
        fun sayLocal(line: String)
        fun refreshRuntimeSettings()
        fun sayThenOpen(line: String, locked: String, open: () -> Unit)
    }

    /** Reply length by voice: changes the stored default, says the result, keeps the mic open for the next request. */
    fun runReplyLength(text: String, cmd: ReplyLengthCommand, fromAssistant: Boolean) {
        val (stop, line) = ReplyLengthCommand.reply(cmd, host.settings.getReplyLength())
        host.settings.setReplyLength(stop)
        AppLogger.i(TAG, "Reply length (${cmd.javaClass.simpleName}): ${stop.id}")
        host.beginResult("reply_length")
        if (!fromAssistant) host.userLine(text)
        host.sayLocal(line)  // sayLocal adds the chat line and, as after any local reply, the mic reopens for the next request
    }

    /** Settings labels by key, for the voice setter's names and replies (built once; ~100 rows). */
    private val settingLabels by lazy { SettingsCatalog(context).rows().associate { it.key to it.label } }

    /** A setting changed by voice: stored through the screen's setters, applied at once, one short line back. False when it was not about a setting. */
    fun runSetSetting(text: String, said: SettingVoice.Said, fromAssistant: Boolean): Boolean {
        val line: String = if (said is SettingVoice.Said.Private) {
            val book = DeviceStore.load(host.settings)
            val connected = app.wakelark.audio.ConnectedDevices.read(context).map { it.id }.toSet()
            val refs = book.all().map { SettingVoice.DeviceRef(it.id, it.name, it.kind, it.id in connected) }
            when (val pick = SettingVoice.device(said.device, refs)) {
                is SettingVoice.DevicePick.Say -> pick.line
                is SettingVoice.DevicePick.One -> {
                    if (fromAssistant) "Marking a device private changes only when you ask for it yourself, or in Settings, Wake word, Devices."
                    else {
                        val already = book.get(pick.device.id)?.privateAudio == said.on
                        if (!already) { book.update(pick.device.id) { it.copy(privateAudio = said.on) }; DeviceStore.save(host.settings) }
                        AppLogger.i(TAG, "Private (read aloud) by voice: ${pick.device.id} = ${said.on}")
                        SettingVoice.privateLine(pick.device.name, said.on, already)
                    }
                }
            }
        } else if (said is SettingVoice.Said.AppSwitch) {
            val apps: Map<String, String> = when (said.list) {
                SettingVoice.AppList.READ -> host.settings.getMessageAppsSeen()
                SettingVoice.AppList.OPEN -> app.wakelark.play.AppLauncher.launcherApps(context).associate { it.pkg to it.label }
            }
            val stored = if (said.list == SettingVoice.AppList.READ) host.settings.getReadAppsOff() else host.settings.getAssistantOpenApps()
            when (val o = SettingVoice.appSwitch(said, apps, stored, fromAssistant)) {
                SettingVoice.AppOutcome.PassOn -> return false
                is SettingVoice.AppOutcome.Say -> o.line
                is SettingVoice.AppOutcome.Change -> {
                    AppLogger.i(TAG, "App list by voice: ${o.list} ${o.pkg} -> ${if (said.on) "on" else "off"}${if (o.already) " (already)" else ""}")
                    if (!o.already && showThenApply(text, fromAssistant, o.list.key, o.line) {
                            if (o.list == SettingVoice.AppList.READ) host.settings.setReadAppsOff(o.next) else host.settings.setAssistantOpenApps(o.next)
                        }) return true
                    o.line
                }
            }
        } else {
            val labels = settingLabels
            when (val o = SettingVoice.decide(SettingVoiceSpecs.all(context, said), labels, said, fromAssistant)) {
                SettingVoice.Outcome.PassOn -> return false
                is SettingVoice.Outcome.Say -> o.line
                is SettingVoice.Outcome.Set -> {
                    val key = o.spec.key
                    val now = SettingVoiceSpecs.current(context, host.settings, key)
                    val already = now == o.value || (now is SettingVoice.Value.Amount && o.value is SettingVoice.Value.Amount && now.v == o.value.v)
                    AppLogger.i(TAG, "Setting by voice: $key = ${SettingVoice.spoken(o.spec, o.value)}${if (already) " (already)" else ""}")
                    val said = SettingVoice.line(o.spec, labels, o.value, already)
                    if (!already && showThenApply(text, fromAssistant, key, said) { SettingVoiceSpecs.apply(context, host.settings, key, o.value) }) return true
                    said
                }
            }
        }
        host.beginResult("set_setting")
        if (!fromAssistant) host.userLine(text)
        host.sayLocal(line)
        return true
    }

    /**
     * Shown first: Settings opens at the row [key] and highlights it, and [store] runs while
     * [line] is said, so the change is seen landing. The change is made even if the conversation is cancelled meanwhile.
     * Without a screen (locked, another app on top) it is stored at once and false comes back for the caller to say [line].
     */
    private fun showThenApply(text: String, fromAssistant: Boolean, key: String, line: String, store: () -> Unit): Boolean {
        val apply = {
            store()
            host.refreshRuntimeSettings()
            powerHolds.updateScreenHold("setting by voice")
            SettingsNavigator.changed(context, key)
        }
        if (!SettingsNavigator.openFromService(context, key)) { apply(); return false }
        host.beginResult("set_setting")
        if (!fromAssistant) host.userLine(text)
        conv.chatAfterSettingShown = true
        handler.postDelayed({ apply() }, SHOW_SETTING_BEFORE_CHANGE_MS)
        host.sayLocal(line)
        return true
    }

    /** Opens Settings at the named setting and says so; false when the words were not about a setting (they go on). */
    fun runOpenSetting(text: String, cmd: SettingsOpenCommand, fromAssistant: Boolean): Boolean {
        val catalog = SettingsCatalog(context)
        val reply = SettingsOpenReply.of(catalog.items(), cmd, fromAssistant)
        AppLogger.i(TAG, "Open setting (${cmd.phrase.take(40)}): ${reply.javaClass.simpleName}")
        when (reply) {
            SettingsOpenReply.PassOn -> return false
            is SettingsOpenReply.Say -> {
                host.beginResult("open_setting")
                if (!fromAssistant) host.userLine(text)
                // No hook: the mic reopens as after any reply, so "Which one: ...?" can be answered without the wake phrase
                // (with Keep listening off, only the lines that ask; startFollowUpListening).
                host.sayLocal(reply.line)  // sayLocal adds the chat line; adding it here too showed it twice
            }
            is SettingsOpenReply.Open -> {
                if (!fromAssistant) host.userLine(text)
                host.beginResult("open_setting")
                host.sayThenOpen(reply.line, "I can't open Settings while the phone is locked or another app is open. Open the app and ask again.") {
                    SettingsNavigator.openFromService(context, reply.key)
                }
            }
        }
        return true
    }

    companion object {
        private const val TAG = "VoiceService"
        /** How long a setting shows highlighted on its screen before a spoken change lands (runSetSetting). */
        private const val SHOW_SETTING_BEFORE_CHANGE_MS = 1_400L
    }
}

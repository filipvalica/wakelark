package app.wakelark.settings

/**
 * The settings [SettingVoice] can change, with the words they go by besides their Settings label, and how each is read
 * and stored. Ranges match the sliders on the Settings pages. Rows left out are in [NOT_BY_VOICE] (with the reason) or
 * [OWN_COMMAND]. The fixed place and the per-device mic settings are on their own screens. Names avoid single words that start a phone
 * command ("timer", "alarm", "reminder", "countdown", "volume", "location").
 */
object SettingVoiceSpecs {
    /** One setting: what it is called and takes ([spec]), how it is read and how it is stored. */
    private class Entry(val spec: SettingVoice.Spec, val read: (SettingsManager) -> SettingVoice.Value?, val write: (android.content.Context, SettingsManager, SettingVoice.Value) -> Unit)

    private fun toggle(key: String, names: List<String>, get: (SettingsManager) -> Boolean, set: (SettingsManager, Boolean) -> Unit, userOnly: Boolean = false) =
        Entry(SettingVoice.Spec(key, names, SettingVoice.Kind.Toggle, userOnly), { SettingVoice.Value.On(get(it)) }, { _, sm, v -> set(sm, (v as SettingVoice.Value.On).on) })

    private fun amount(key: String, unit: SettingVoice.AmountUnit, range: ClosedFloatingPointRange<Double>, step: Double, names: List<String>,
                       get: (SettingsManager) -> Double, set: (SettingsManager, Double) -> Unit, userOnly: Boolean = false) =
        Entry(SettingVoice.Spec(key, names, SettingVoice.Kind.Amount(unit, range.start, range.endInclusive, step), userOnly),
            { SettingVoice.Value.Amount(Math.round(get(it) * 1000.0) / 1000.0, 0) }, { _, sm, v -> set(sm, (v as SettingVoice.Value.Amount).v) })

    private fun choice(key: String, options: List<SettingVoice.Option>, names: List<String>, get: (SettingsManager) -> String?,
                       set: (android.content.Context, SettingsManager, String) -> Unit, userOnly: Boolean = false) =
        Entry(SettingVoice.Spec(key, names, SettingVoice.Kind.Choice(options), userOnly),
            { sm -> get(sm)?.let { id -> options.firstOrNull { it.id == id } }?.let { SettingVoice.Value.Pick(it) } },
            { ctx, sm, v -> set(ctx, sm, (v as SettingVoice.Value.Pick).option.id) })

    /** A choice over an enum: [id] is what is stored and matched, [words] extra things that may be said for an entry. */
    private fun <E> enumChoice(key: String, entries: List<E>, id: (E) -> String, label: (E) -> String, names: List<String>, get: (SettingsManager) -> E?,
                               set: (SettingsManager, E) -> Unit, words: (E) -> List<String> = { emptyList() }, userOnly: Boolean = false) =
        choice(key, entries.map { opt(id(it), label(it), *words(it).toTypedArray()) }, names, { sm -> get(sm)?.let(id) },
            { _, sm, v -> entries.firstOrNull { id(it) == v }?.let { set(sm, it) } }, userOnly)

    private fun opt(id: String, label: String, vararg words: String) = SettingVoice.Option(id, label, words.toList() + label.lowercase())
    private fun r(a: Number, b: Number) = a.toDouble()..b.toDouble()

    private val S = SettingVoice.AmountUnit.SECONDS
    private val M = SettingVoice.AmountUnit.MINUTES
    private val FOLLOW_PHONE = opt(SpeechPrefs.SYSTEM, "Follow the phone", "phone", "follow phone", "follow the phone", "automatic", "auto", "system")

    private val ENTRIES: List<Entry> = listOf(
        amount("sleep_timer", M, r(app.wakelark.service.SleepTimer.MIN_MINUTES, app.wakelark.service.SleepTimer.MAX_MINUTES), app.wakelark.service.SleepTimer.STEP_MINUTES.toDouble(),
            listOf("sleep timer", "auto off"), { it.getSleepTimerMinutes().toDouble() }, { sm, d -> sm.setSleepTimerMinutes(d.toInt()) }),
        amount("api_timeout", S, r(5, 60), 5.0, listOf("server timeout", "server wait"), { it.getApiTimeout().toDouble() }, { sm, d -> sm.setApiTimeout(d.toInt()) }),
        amount("wake_sensitivity", SettingVoice.AmountUnit.NUMBER, r(0.3, 0.8), 0.05, listOf("wake sensitivity", "wake word sensitivity", "sensitivity"),
            { it.getWakeWordSensitivity().toDouble() }, { sm, d -> sm.setWakeWordSensitivity(d.toFloat()) }),
        toggle("voice_button", listOf("voice button", "headset button", "earbuds button"), SettingsManager::isVoiceButton, SettingsManager::setVoiceButton),
        toggle("wake_on_device", listOf("wake on device", "on device wake", "offline wake"), SettingsManager::isWakeOnDevice, SettingsManager::setWakeOnDevice),
        enumChoice("patience", Patience.entries, { it.name.lowercase() }, { it.label }, listOf("patience", "listening patience"), SettingsManager::getPatience, SettingsManager::setPatience),
        enumChoice("interrupting", InterruptMode.entries, { it.stored }, { it.label }, listOf("interrupting", "interruptions", "barge in"), SettingsManager::getInterruptChoice, SettingsManager::setInterruptChoice,
            words = { when (it) { InterruptMode.TALK -> listOf("talk over", "talk over me"); InterruptMode.WAKE -> listOf("wake phrase", "wake word", "wake phrase only"); else -> emptyList() } }),
        amount("reply_window", S, r(5, 30), 5.0, listOf("reply window", "follow up window", "silence timeout"), { it.getSilenceTimeout().toDouble() }, { sm, d -> sm.setSilenceTimeout(d.toInt()) }),
        toggle("keep_listening", listOf("keep listening", "continuous listening"), SettingsManager::isKeepListening, SettingsManager::setKeepListening),
        amount("keep_listening_seconds", S, r(app.wakelark.service.KeepListening.MIN_SECONDS, app.wakelark.service.KeepListening.MAX_SECONDS), 1.0, listOf("keep listening", "keep listening time"),
            { it.getKeepListeningSeconds().toDouble() }, { sm, d -> sm.setKeepListeningSeconds(d.toInt()) }),
        amount("held_reply_minutes", M, r(SettingsManager.HELD_RANGE.first, SettingsManager.HELD_RANGE.last), 5.0, listOf("paused reply", "held reply"),
            { it.getHeldReplyMinutes().toDouble() }, { sm, d -> sm.setHeldReplyMinutes(d.toInt()) }),
        amount("send_wait", S, r(0.5, 5.0), 0.5, listOf("send wait", "send delay", "wait after you stop"), { it.getSendWaitMs() / 1000.0 }, { sm, d -> sm.setSendWaitMs(Math.round(d * 1000)) }),
        amount("answer_pause", S, r(1.0, 4.0), 0.1, listOf("answer pause", "pause inside an answer"), { it.getAnswerPauseMs() / 1000.0 }, { sm, d -> sm.setAnswerPauseMs(Math.round(d * 1000)) }),
        enumChoice("cue_mode", CueMode.entries, { it.stored }, { it.label }, listOf("cue style", "cues", "sound cues", "cue mode"), SettingsManager::getCueMode, SettingsManager::setCueMode,
            words = { when (it) { CueMode.TONES -> listOf("tone", "beeps", "sounds"); CueMode.SPOKEN -> listOf("voice", "words"); else -> emptyList() } }),
        amount("cue_volume", SettingVoice.AmountUnit.PERCENT, r(0, 100), 5.0, listOf("cue volume", "beep volume", "tone volume"),
            { Math.round(it.getCueVolume() * 100.0).toDouble() }, { sm, d -> sm.setCueVolume((d / 100.0).toFloat()) }),
        amount("tts_rate", SettingVoice.AmountUnit.TIMES, r(0.5, 2.0), 0.1, listOf("speech speed", "speaking speed", "voice speed", "speech rate"),
            { Math.round(it.getTtsSpeechRate() * 10.0) / 10.0 }, { sm, d -> sm.setTtsSpeechRate(d.toFloat()) }),
        amount("tts_pitch", SettingVoice.AmountUnit.TIMES, r(0.5, 2.0), 0.1, listOf("voice pitch", "speech pitch", "pitch"),
            { Math.round(it.getTtsPitch() * 10.0) / 10.0 }, { sm, d -> sm.setTtsPitch(d.toFloat()) }),
        choice("time_format", listOf(opt(SpeechPrefs.TIME_12, "12 hour", "12", "12 hours", "am pm"), opt(SpeechPrefs.TIME_24, "24 hour", "24", "24 hours"), FOLLOW_PHONE),
            listOf("time format", "clock format"), SettingsManager::getTimeFormat, { _, sm, v -> sm.setTimeFormat(v) }),
        choice("units", listOf(opt(SpeechPrefs.METRIC, "Metric", "kilometers", "celsius"), opt(SpeechPrefs.IMPERIAL, "Imperial", "miles", "fahrenheit"), FOLLOW_PHONE),
            listOf("units", "measurement units"), SettingsManager::getUnits, { _, sm, v -> sm.setUnits(v) }),
        toggle("read_aloud", listOf("read messages aloud", "read texts aloud", "read aloud"), SettingsManager::isReadMessagesAloud, SettingsManager::setReadMessagesAloud),
        toggle("mark_read", listOf("mark as read", "mark messages read"), SettingsManager::isMarkReadAfterReading, SettingsManager::setMarkReadAfterReading),
        toggle("show_message_text", listOf("show message text", "message text"), SettingsManager::isShowMessageText, SettingsManager::setShowMessageText),
        toggle("wake_clips", listOf("wake clips", "save wake audio"), SettingsManager::isWakeClips, SettingsManager::setWakeClips, userOnly = true),
        toggle("tell_phone_actions", listOf("tell the assistant what the phone did", "phone actions", "what the phone did", "command results"), SettingsManager::isTellPhoneActions, SettingsManager::setTellPhoneActions, userOnly = true),
        toggle("share_alarms_timers", listOf("share alarms and timers", "let the assistant see my alarms"), SettingsManager::isShareAlarmsTimers, SettingsManager::setShareAlarmsTimers, userOnly = true),
        toggle("share_settings", listOf("share my settings", "let the assistant see my settings"), SettingsManager::isShareSettings, SettingsManager::setShareSettings, userOnly = true),
        toggle("diag_upload", listOf("debug log upload", "send debug log", "log upload"), SettingsManager::isDiagUpload, SettingsManager::setDiagUpload, userOnly = true),
        toggle("camera_save_copy", listOf("save pictures", "save camera pictures"), SettingsManager::isCameraSaveCopy, SettingsManager::setCameraSaveCopy, userOnly = true),
        // The fixed place needs a map pick, so it is not offered here.
        enumChoice("share_location", app.wakelark.location.LocationMode.entries.filter { it != app.wakelark.location.LocationMode.FIXED }, { it.id },
            { when (it) { app.wakelark.location.LocationMode.SEND -> "Send it"; app.wakelark.location.LocationMode.ASK -> "Ask each time"; else -> "Don't send it" } },
            listOf("location sharing", "share location", "share my location"), SettingsManager::getLocationMode, SettingsManager::setLocationMode,
            words = { when (it) { app.wakelark.location.LocationMode.SEND -> listOf("send", "always", "on"); app.wakelark.location.LocationMode.ASK -> listOf("ask", "ask first"); else -> listOf("none", "off", "never", "dont send") } },
            userOnly = true),
        choice("message_sharing", listOf(opt(MessageSharing.OFF.stored, "Off", "never", "none"), opt(MessageSharing.ASK.stored, "When I ask", "ask", "when i ask"), opt(MessageSharing.ALWAYS.stored, "Always", "on")),
            listOf("message sharing", "share messages", "share incoming messages"), { it.getMessageSharing().stored }, { ctx, sm, v ->
                MessageSharing.entries.firstOrNull { it.stored == v }?.let { mode ->
                    // What Settings does on leaving "When I ask" (MessageSharingChange); the server-copy question needs the screen.
                    if (sm.getMessageSharing() == MessageSharing.ASK && mode != MessageSharing.ASK) app.wakelark.texts.LocalInbox.clear(ctx)
                    sm.setMessageSharing(mode)
                }
            }, userOnly = true),
        choice("write_mode", listOf(opt(WriteMode.CONFIRM, "Confirm first", "confirm", "ask first"), opt(WriteMode.UNDO, "Write with a cancel window", "undo", "write at once", "cancel window")),
            listOf("write mode", "saving notes"), SettingsManager::getWriteMode, { _, sm, v -> sm.setWriteMode(v) }, userOnly = true),
        toggle("send_without_yes", listOf("send without yes", "send texts without a yes"), SettingsManager::isSendWithoutYes, SettingsManager::setSendWithoutYes, userOnly = true),
        amount("cancel_window", S, r(WriteMode.MIN_SECONDS, WriteMode.MAX_SECONDS), 1.0, listOf("cancel window", "undo window"),
            { (it.getCountdownMs() / 1000L).toDouble() }, { sm, d -> sm.setCountdownMs(d.toLong() * 1000L) }, userOnly = true),
        enumChoice("theme", ThemeMode.entries, { it.stored }, { it.label }, listOf("theme", "appearance"), SettingsManager::getThemeMode, SettingsManager::setThemeMode, words = { listOf(it.stored) }),
        toggle("markdown", listOf("markdown", "formatted replies", "formatting"), SettingsManager::isMarkdownEnabled, SettingsManager::setMarkdownEnabled),
        enumChoice("log_level", app.wakelark.util.DiagLevel.entries, { it.name.lowercase() }, { it.label }, listOf("log detail", "log level", "logging"),
            { app.wakelark.util.DiagLevel.fromStored(it.getLogLevel()) }, { sm, l -> sm.setLogLevel(l.level) }),
        enumChoice("reminder_delivery", app.wakelark.timers.ReminderDelivery.entries, { it.stored },
            { if (it == app.wakelark.timers.ReminderDelivery.PHONE) "On this phone" else "Through the server" }, listOf("reminder delivery"),
            SettingsManager::getReminderDelivery, SettingsManager::setReminderDelivery,
            words = { if (it == app.wakelark.timers.ReminderDelivery.PHONE) listOf("phone", "this phone") else listOf("server") }),
        enumChoice("watch_remarks", app.wakelark.camera.WatchRemarks.entries, { it.id },
            { when (it) { app.wakelark.camera.WatchRemarks.ASK -> "Only when I ask"; app.wakelark.camera.WatchRemarks.IMPORTANT -> "Only for something important"; else -> "When something changes" } },
            listOf("watch mode remarks", "watch remarks"), SettingsManager::getWatchRemarks, SettingsManager::setWatchRemarks,
            words = { when (it) { app.wakelark.camera.WatchRemarks.ASK -> listOf("when i ask", "ask", "on request"); app.wakelark.camera.WatchRemarks.IMPORTANT -> listOf("important", "quiet"); else -> listOf("changes", "normal") } }),
        toggle("shutter_sound", listOf("shutter sound", "camera click", "photo sound"), SettingsManager::isShutterSound, SettingsManager::setShutterSound),
        toggle("alarm_vibrate", listOf("vibrate on an alarm", "vibration for alarms"), SettingsManager::isAlarmVibrate, SettingsManager::setAlarmVibrate),
        toggle("shutter_vibrate", listOf("shutter vibration", "vibrate on a picture", "photo vibration"), SettingsManager::isShutterVibrate, SettingsManager::setShutterVibrate),
        toggle("boxes_follow", listOf("track the item", "boxes follow", "item tracking"), SettingsManager::isCameraBoxesFollow, SettingsManager::setCameraBoxesFollow),
        amount("snooze_minutes", M, r(SettingsManager.SNOOZE_RANGE.first, SettingsManager.SNOOZE_RANGE.last), 1.0, listOf("snooze", "snooze time"),
            { it.getSnoozeMinutes().toDouble() }, { sm, d -> sm.setSnoozeMinutes(d.toInt()) }),
        amount("alarm_ring_minutes", M, r(SettingsManager.RING_RANGE.first, SettingsManager.RING_RANGE.last), 1.0, listOf("alarm ring time", "ring time"),
            { it.getAlarmRingMinutes().toDouble() }, { sm, d -> sm.setAlarmRingMinutes(d.toInt()) }),
        amount("watch_interval", S, r(app.wakelark.camera.WatchPolicy.MIN_INTERVAL_S, app.wakelark.camera.WatchPolicy.MAX_INTERVAL_S), 5.0,
            listOf("watch interval", "watch mode interval"), { it.getWatchIntervalSec().toDouble() }, { sm, d -> sm.setWatchIntervalSec(d.toInt()) }),
        // v67 ("any settings by voice", 2026-11-17)
        choice("tts_text_mode", listOf(opt(SettingsManager.TTS_MODE_NONE.toString(), "None", "plain", "plain text", "off", "raw"),
                opt(SettingsManager.TTS_MODE_CUSTOM_RULES.toString(), "Custom rules", "custom", "rules", "default", "on"),
                opt(SettingsManager.TTS_MODE_SPEECH_MARKDOWN.toString(), "SpeechMarkdown", "speech markdown")),
            listOf("text reading mode", "how text is read aloud", "pronunciation rules", "read aloud rules"), { it.getTtsSubstitutionMode().toString() },
            { _, sm, v -> sm.setTtsSubstitutionMode(v.toInt()) }),
        choice("accent_color", listOf("Orange", "Blue", "Green", "Purple", "Red", "Teal").mapIndexed { i, name -> opt(SettingsManager.ACCENT_COLOR_PRESETS[i], name) },
            listOf("accent colour", "accent color", "highlight colour", "highlight color", "app colour", "app color"),
            { sm -> SettingsManager.ACCENT_COLOR_PRESETS.firstOrNull { it.equals(sm.getUserAccentColor(), ignoreCase = true) } },
            { _, sm, v -> sm.setUserAccentColor(v) }),
    ) + app.wakelark.commands.PhoneCommand.entries.filter { it.switchable }.map { c ->
        toggle("command_${c.id}", listOf("${c.title} command", "${c.spoken} command", "${c.title} voice command"), { sm -> c !in sm.getCommandsOff() }, { sm, on -> sm.setCommandOn(c, on) })
    }

    private val BY_KEY = ENTRIES.associateBy { it.spec.key }

    /** The settings that need no phone to describe; [all] adds the ones built from installed apps. */
    val ALL: List<SettingVoice.Spec> = ENTRIES.map { it.spec }

    /** "Set the music app to Spotify": the options are the music apps installed now (play/PlayLauncher). */
    private fun musicEntry(ctx: android.content.Context): Entry = choice("music_app",
        listOf(opt("", "Automatic", "auto", "any", "none")) + app.wakelark.play.PlayLauncher.installed(ctx).map { opt(it.pkg, it.label) },
        listOf("music app", "music player", "player app", "default player"), { it.getMusicApp() }, { _, sm, v -> sm.setMusicApp(v) })

    /** [ALL], plus the music app only when [said] names it: listing the installed players is a PackageManager query. */
    fun all(ctx: android.content.Context, said: SettingVoice.Said): List<SettingVoice.Spec> {
        val name = when (said) { is SettingVoice.Said.To -> said.name; is SettingVoice.Said.Switch -> said.name; else -> "" }
        return if (Regex("\\b(?:music|player)\\b").containsMatchIn(name)) ALL + musicEntry(ctx).spec else ALL
    }

    private fun entry(ctx: android.content.Context, key: String): Entry? = BY_KEY[key] ?: if (key == "music_app") musicEntry(ctx) else null

    /** The stored value now, to say "already"; null for a key this does not cover. */
    fun current(ctx: android.content.Context, sm: SettingsManager, key: String): SettingVoice.Value? = entry(ctx, key)?.read?.invoke(sm)

    /** Stores [v] for [key] through the same setters the Settings screen uses. */
    fun apply(ctx: android.content.Context, sm: SettingsManager, key: String, v: SettingVoice.Value) { entry(ctx, key)?.write?.invoke(ctx, sm, v) }

    /**
     * Settings rows that voice does not change, and why. A test holds every Settings row to either a voice entry, its own
     * spoken command, or a reason here, so a new row cannot be missed.
     */
    val NOT_BY_VOICE: Map<String, String> = mapOf(
        "alarm_sound" to "the phone's alarm sounds are picked from the system list, which has no names the voice could match reliably",
        "server_address" to "a wrong address cuts the app off from the server, and it could not be put back by voice",
        "api_token" to "a secret, never spoken or written into a reply",
        "assistant_name" to "it changes the wake phrase, which Settings tests as it is typed",
        "wake_phrase" to "Settings checks the phrase can be heard on the device as it is typed",
        "share_contacts" to "turning it on asks for the contacts permission, which only the Settings screen can do",
        "assistant_personality" to "free text, edited as text",
        "about_me" to "free text, edited as text",
        "word_fixes" to "a free-text list of corrections, edited as text",
        "calendar_exclude_notes" to "free text matched against event notes, edited as text",
        "tts_voice" to "the voices are the engine's codes, chosen by listening to them",
        "cue_sounds" to "a page of one sound per cue, chosen by listening to them",
        "clear_messages" to "deletes message history; a button in Settings so it is never done by mishearing",
    )

    /** Rows set by voice through their own commands, not this table. */
    val OWN_COMMAND: Map<String, String> = mapOf(
        "reply_length" to "settings/ReplyLength (\"make replies longer\")",
        "calibrate_wake" to "wakeword/WakeCalibrateCommand (\"calibrate the wake word\")",
        "devices" to "SettingVoice.Said.Private (\"mark the car as private\")",
        "read_apps" to "SettingVoice.Said.AppSwitch (\"stop reading Telegram messages\")",
        "open_apps" to "SettingVoice.Said.AppSwitch (\"let Isaac open Spotify\")",
    )
}

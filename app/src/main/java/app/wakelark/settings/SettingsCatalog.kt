package app.wakelark.settings

import android.content.Context
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import app.wakelark.R
import app.wakelark.camera.WatchRemarks
import app.wakelark.commands.PhoneCommand
import app.wakelark.play.AppEntry
import app.wakelark.play.OpenAppsChoices
import app.wakelark.state.PhoneState
import app.wakelark.util.DiagLevel
import java.util.Locale

/**
 * Every row of Settings in one list: its stable key, the words Settings shows for it, the
 * page and row to open, a few synonyms for search, and its current value as Settings shows it.
 * Three things read it: the search box ([SettingsSearch]), "take me to that setting"
 * ([SettingsNavigator]) and the `settings` section of the phone state (state/PhoneState), so
 * the assistant can answer "is X on" from the same words the user sees.
 *
 * To add a setting: one [Row] here (next to its layout row), keyed once and never renamed. A
 * row with [inState] false is findable by search but never sent anywhere (the API token, the
 * server address, buttons).
 */
class SettingsCatalog(private val ctx: Context) {
    class Row(
        val key: String,
        val label: String,
        val description: String,
        val page: SettingsPage,
        @IdRes val rowId: Int,
        val synonyms: List<String>,
        val inState: Boolean,
        val value: (SettingsManager, List<AppEntry>) -> String,
    ) {
        fun item() = SettingsSearch.Item(key, label, description, synonyms)
    }

    private fun s(@StringRes id: Int) = ctx.getString(id)
    private fun onOff(b: Boolean) = s(if (b) R.string.settings_value_on else R.string.settings_value_off)

    private fun row(
        key: String, @StringRes label: Int, @StringRes desc: Int, page: SettingsPage, @IdRes rowId: Int, synonyms: List<String> = emptyList(),
        inState: Boolean = true, value: (SettingsManager, List<AppEntry>) -> String = { _, _ -> "" },
    ) = Row(key, s(label), if (desc == 0) "" else s(desc), page, rowId, synonyms, inState, value)

    private fun switchRow(key: String, @StringRes label: Int, @StringRes desc: Int, page: SettingsPage, @IdRes rowId: Int, synonyms: List<String>, get: (SettingsManager) -> Boolean) =
        row(key, label, desc, page, rowId, synonyms) { sm, _ -> onOff(get(sm)) }

    fun rows(): List<Row> = pageRows() + commandRows()

    private fun pageRows(): List<Row> = listOf(
        // Assistant & server
        row("server_address", R.string.hint_server_address, 0, SettingsPage.ASSISTANT, R.id.input_server_address, listOf("url", "host", "connection", "bridge"), inState = false),
        row("api_token", R.string.hint_api_token, 0, SettingsPage.ASSISTANT, R.id.input_api_token, listOf("password", "key", "secret", "login"), inState = false),
        row("assistant_name", R.string.hint_assistant_name, 0, SettingsPage.ASSISTANT, R.id.layout_assistant_name, listOf("rename", "call it", "wake name")) { sm, _ -> sm.getAssistantName() },
        // Sent in their own keys of the phone state, not as 80-character setting values.
        row("assistant_personality", R.string.hint_assistant_personality, R.string.label_assistant_personality_summary, SettingsPage.ASSISTANT, R.id.input_assistant_personality, listOf("tone", "style", "how it talks", "persona", "character"), inState = false),
        row("about_me", R.string.hint_about_me, R.string.label_about_me_summary, SettingsPage.ASSISTANT, R.id.input_about_me, listOf("my name", "my family", "my job", "tell it about me", "background"), inState = false),
        row("api_timeout", R.string.slider_title_server_timeout, R.string.slider_summary_server_timeout, SettingsPage.ASSISTANT, R.id.row_api_timeout, listOf("wait", "give up", "slow server", "server timeout", "timeout")) { sm, _ -> "${sm.getApiTimeout()} s" },
        row("reminder_delivery", R.string.label_reminder_delivery, 0, SettingsPage.ASSISTANT, R.id.layout_reminders, listOf("alarm", "notify", "hook", "reminders", "on this phone", "through the server")) { sm, _ ->
            s(if (sm.getReminderDelivery() == app.wakelark.timers.ReminderDelivery.SERVER) R.string.reminder_delivery_server else R.string.reminder_delivery_phone)
        },
        // Wake word
        row("wake_sensitivity", R.string.label_ww_sensitivity, R.string.slider_summary_sensitivity, SettingsPage.WAKE, R.id.row_ww_sensitivity, listOf("threshold", "false wakes", "misses", "hear me")) { sm, _ ->
            String.format(Locale.US, "%.2f", sm.getWakeWordSensitivity())
        },
        row("voice_button", R.string.label_voice_button, R.string.label_voice_button_summary, SettingsPage.WAKE, R.id.switch_voice_button, listOf("earbuds button", "car button", "headset button", "touch and hold")) { sm, _ -> onOff(sm.isVoiceButton()) },
        row("wake_phrase", R.string.hint_wake_phrase, 0, SettingsPage.WAKE, R.id.input_wake_phrase, listOf("hey", "keyword", "trigger words")) { sm, _ -> sm.getWakePhrase() },
        row("wake_on_device", R.string.label_wake_on_device, R.string.label_wake_on_device_summary, SettingsPage.WAKE, R.id.switch_wake_on_device, listOf("offline", "local", "google speech", "pauses music", "on-device wake listener")) { sm, _ -> onOff(sm.isWakeOnDevice()) },
        row("devices", R.string.devices_row_title, R.string.devices_row_summary, SettingsPage.WAKE, R.id.row_devices, listOf("mic gain", "road noise", "noise filter", "microphone", "earbuds", "car", "headset", "bluetooth", "calibrate", "phone mic", "device mic", "quiet", "boost", "devices", "keep screen on", "keep phone on", "charging", "dock", "screen off", "lock", "private", "read aloud on this device")) { sm, _ ->
            val all = DeviceStore.load(sm).all().filter { !it.isPhone }
            val keep = all.filter { it.keepScreenOn }.joinToString(", ") { it.name }
            val private = all.filter { it.privateAudio }.joinToString(", ") { it.name }.ifEmpty { "none" }
            if (all.isEmpty()) s(R.string.devices_phone_alone)
            else "${all.size}; private (messages read aloud): $private" + (if (keep.isEmpty()) "" else "; screen kept on while charging with $keep")
        },
        // Conversation
        row("patience", R.string.patience_title, 0, SettingsPage.LISTENING, R.id.radio_patience, listOf("timing", "quick", "relaxed", "wait", "cut in", "pause", "cut off", "cuts me off", "interrupts me", "stops listening too soon")) { sm, _ -> Patience.summary(sm.getPatience()) },
        row("interrupting", R.string.settings_head_interrupting, 0, SettingsPage.LISTENING, R.id.radio_interrupt, listOf("barge in", "talk over", "stop the reply", "interrupt")) { sm, _ -> sm.getInterruptChoice().label },
        row("word_fixes", R.string.hint_word_fixes, R.string.label_word_fixes_help, SettingsPage.LISTENING, R.id.input_word_fixes, listOf("names", "vocabulary", "mishears", "dictionary", "wrong words")) { sm, _ ->
            sm.getWordFixes().lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { s(R.string.settings_value_none) }
        },
        row("calendar_exclude_notes", R.string.hint_calendar_exclude, R.string.label_calendar_exclude_help, SettingsPage.LISTENING, R.id.input_calendar_exclude, listOf("calendar", "reminders", "tasks", "leave out", "hide events", "filter")) { sm, _ ->
            sm.getCalendarExclude().ifEmpty { s(R.string.settings_value_none) }
        },
        row("reply_window", R.string.slider_title_reply_window, R.string.slider_summary_reply_window, SettingsPage.LISTENING, R.id.row_silence, listOf("silence", "timeout", "listen time", "follow up", "reply window")) { sm, _ -> "${sm.getSilenceTimeout()} s" },
        row("keep_listening", R.string.label_keep_listening, R.string.label_keep_listening_summary, SettingsPage.LISTENING, R.id.switch_keep_listening, listOf("continuous", "conversation mode", "no wake word", "follow up", "keep the mic open")) { sm, _ -> onOff(sm.isKeepListening()) },
        row("held_reply_minutes", R.string.slider_title_held_reply, R.string.slider_summary_held_reply, SettingsPage.LISTENING, R.id.row_held_reply, listOf("resume", "paused reply", "pick up", "how long")) { sm, _ -> "${sm.getHeldReplyMinutes()} min" },
        row("sleep_timer", R.string.slider_title_sleep_timer, R.string.slider_summary_sleep_timer, SettingsPage.LISTENING, R.id.row_sleep_timer, listOf("auto off", "turn off", "battery", "disarm", "voice mode off", "sleep")) { sm, _ ->
            app.wakelark.timers.TimerCommand.spoken(sm.getSleepTimerMinutes() * 60_000L)
        },
        row("keep_listening_seconds", R.string.slider_title_keep_listening, R.string.slider_summary_keep_listening, SettingsPage.LISTENING, R.id.row_keep_listening, listOf("continuous", "how long", "listen time")) { sm, _ -> "${sm.getKeepListeningSeconds()} s" },
        row("send_wait", R.string.slider_title_send_delay, R.string.slider_summary_send_delay, SettingsPage.LISTENING, R.id.row_send_wait, listOf("end of speech", "delay", "answer later", "wait after you stop", "unfinished sentence")) { sm, _ ->
            String.format(Locale.US, "%.1f s", sm.getSendWaitMs() / 1000f)
        },
        row("answer_pause", R.string.slider_title_mid_answer_pause, R.string.slider_summary_mid_answer_pause, SettingsPage.LISTENING, R.id.row_answer_pause, listOf("pause", "thinking time", "mid sentence", "pause inside an answer", "cut off", "cuts me off", "end of speech")) { sm, _ ->
            String.format(Locale.US, "%.1f s", sm.getAnswerPauseMs() / 1000f)
        },
        // Sounds & voice
        row("cue_mode", R.string.label_sound_cues, R.string.cue_info, SettingsPage.SPEECH, R.id.radio_cue_mode, listOf("beep", "tone", "chime", "spoken cues", "cue style", "cues")) { sm, _ -> sm.getCueMode().label },
        row("cue_volume", R.string.slider_title_cue_volume, R.string.slider_summary_cue_volume, SettingsPage.SPEECH, R.id.row_cue_volume, listOf("beep volume", "tone volume", "loud", "quiet")) { sm, _ -> "${(sm.getCueVolume() * 100).toInt()}%" },
        row("tts_voice", R.string.voice_row_title, 0, SettingsPage.SPEECH, R.id.row_voice, listOf("accent", "speaker", "language", "male", "female")) { sm, _ -> sm.getTtsVoiceName().ifBlank { s(R.string.label_system_default) } },
        row("tts_rate", R.string.slider_title_tts_speed, R.string.slider_summary_tts_speed, SettingsPage.SPEECH, R.id.row_tts_rate, listOf("rate", "talk faster", "talk slower", "fast", "slow")) { sm, _ -> String.format(Locale.US, "%.1fx", sm.getTtsSpeechRate()) },
        row("tts_pitch", R.string.slider_title_tts_pitch, R.string.slider_summary_tts_pitch, SettingsPage.SPEECH, R.id.row_tts_pitch, listOf("high", "low", "deep", "tone of voice")) { sm, _ -> String.format(Locale.US, "%.1fx", sm.getTtsPitch()) },
        row("cue_sounds", R.string.cue_sounds_row, R.string.cue_sounds_row_summary, SettingsPage.SPEECH, R.id.row_cue_sounds, listOf("ready tone", "done tone", "thinking tone", "heard you", "cue sounds")) { sm, _ ->
            "${s(R.string.label_wake_sound)} ${sm.getWakeSound()}, ${s(R.string.label_tick_sound)} ${sm.getTickSound()}, ${s(R.string.label_end_sound)} ${sm.getEndSound()}, ${s(R.string.label_stt_accepted_sound)} ${sm.getSttAcceptedSound()}"
        },
        row("time_format", R.string.label_time_format, 0, SettingsPage.SPEECH, R.id.dropdown_time_format, listOf("12 hour", "24 hour", "clock", "am pm")) { sm, _ ->
            s(when (sm.getTimeFormat()) { SpeechPrefs.TIME_12 -> R.string.pref_time_12h; SpeechPrefs.TIME_24 -> R.string.pref_time_24h; else -> R.string.pref_follow_phone })
        },
        row("units", R.string.label_units, 0, SettingsPage.SPEECH, R.id.dropdown_units, listOf("metric", "imperial", "miles", "kilometers", "fahrenheit", "celsius")) { sm, _ ->
            s(when (sm.getUnits()) { SpeechPrefs.METRIC -> R.string.pref_units_metric; SpeechPrefs.IMPERIAL -> R.string.pref_units_imperial; else -> R.string.pref_follow_phone })
        },
        row("reply_length", R.string.slider_title_reply_length, R.string.slider_summary_reply_length, SettingsPage.SPEECH, R.id.row_reply_length, listOf("how long", "answer length", "longer answers", "shorter answers", "podcast", "brief", "detailed", "short version", "long version", "talk longer")) { sm, _ -> sm.getReplyLength().summary },
        row("calibrate_wake", R.string.btn_calibrate_wake, R.string.btn_calibrate_wake_summary, SettingsPage.WAKE, R.id.btn_calibrate_wake, listOf("gain", "wake word", "tune", "setup", "microphone", "car", "earbuds", "train"), inState = false),
        // Messages
        row("read_aloud", R.string.label_read_aloud, R.string.label_read_aloud_summary, SettingsPage.MESSAGES, R.id.switch_read_aloud, listOf("texts", "announce", "notifications", "sms", "mute")) { sm, _ ->
            // While "mute messages for ..." is active the value says so (app/texts/MessageMute); no setting of its own.
            onOff(sm.isReadMessagesAloud()) + (app.wakelark.texts.MessageMute.status(ctx)?.let { ", " + it.replaceFirstChar { c -> c.lowercase() } } ?: "")
        },
        row("read_apps", R.string.btn_read_apps, 0, SettingsPage.MESSAGES, R.id.btn_read_apps, listOf("whatsapp", "messaging apps", "which apps", "mute app")) { sm, _ ->
            val off = sm.getReadAppsOff().size
            if (off == 0) s(R.string.settings_value_all) else ctx.resources.getQuantityString(R.plurals.settings_value_n_off, off, off)
        },
        switchRow("mark_read", R.string.label_mark_read, R.string.label_mark_read_summary, SettingsPage.MESSAGES, R.id.switch_mark_read, listOf("read receipt", "seen", "mark messages read after reading"), SettingsManager::isMarkReadAfterReading),
        switchRow("show_message_text", R.string.label_show_message_text, R.string.label_show_message_text_summary, SettingsPage.MESSAGES, R.id.switch_show_message_text, listOf("history", "chat", "hide texts", "show message text in chat"), SettingsManager::isShowMessageText),
        // Privacy
        switchRow("wake_clips", R.string.label_wake_clips, R.string.label_wake_clips_summary, SettingsPage.PRIVACY, R.id.switch_wake_clips, listOf("recordings", "audio", "training", "tuning", "save clips", "wake word data"), SettingsManager::isWakeClips),
        row("share_location", R.string.label_share_location, R.string.label_share_location_summary, SettingsPage.PRIVACY, R.id.radio_location_mode, listOf("gps", "where am i", "nearby", "position", "weather", "nearest", "map", "fixed place", "home")) { sm, _ ->
            val mode = sm.getLocationMode()
            val label = s(when (mode) {
                app.wakelark.location.LocationMode.SEND -> R.string.location_mode_send
                app.wakelark.location.LocationMode.ASK -> R.string.location_mode_ask
                app.wakelark.location.LocationMode.NONE -> R.string.location_mode_none
                app.wakelark.location.LocationMode.FIXED -> R.string.location_mode_fixed
            })
            if (app.wakelark.location.LocationMode.refreshesInBackground(mode, app.wakelark.parking.ParkingManager.hasPermission(ctx)))
                "$label, ${app.wakelark.location.LocationMode.BACKGROUND_NOTE}" else label
        },
        switchRow("camera_save_copy", R.string.label_camera_save_copy, R.string.label_camera_save_copy_summary, SettingsPage.PRIVACY, R.id.switch_camera_save_copy, listOf("photos", "pictures", "gallery", "screenshots"), SettingsManager::isCameraSaveCopy),
        switchRow("tell_phone_actions", R.string.label_tell_phone_actions, R.string.label_tell_phone_actions_summary, SettingsPage.PRIVACY, R.id.switch_tell_phone_actions, listOf("phone did", "command results", "what you did", "recent actions", "action log", "did you open it"), SettingsManager::isTellPhoneActions),
        switchRow("share_alarms_timers", R.string.label_share_alarms_timers, R.string.label_share_alarms_timers_summary, SettingsPage.PRIVACY, R.id.switch_share_alarms_timers, listOf("alarms", "timers", "what is set", "see my alarms"), SettingsManager::isShareAlarmsTimers),
        switchRow("share_settings", R.string.label_share_settings, R.string.label_share_settings_summary, SettingsPage.PRIVACY, R.id.switch_share_settings, listOf("settings list", "what is on", "see my settings"), SettingsManager::isShareSettings),
        switchRow("share_contacts", R.string.label_share_contacts, R.string.label_share_contacts_summary, SettingsPage.PRIVACY, R.id.switch_share_contacts, listOf("address book", "phone numbers", "people", "look up a number"), SettingsManager::isShareContacts),
        switchRow("diag_upload", R.string.label_diag_upload, R.string.label_diag_upload_summary, SettingsPage.PRIVACY, R.id.switch_diag_upload, listOf("logs", "debug", "troubleshooting", "send log"), SettingsManager::isDiagUpload),
        row("message_sharing", R.string.label_share_messages, R.string.label_share_messages_summary, SettingsPage.PRIVACY, R.id.radio_share_messages, listOf("texts", "inbox", "incoming", "sms", "privacy")) { sm, _ ->
            s(when (sm.getMessageSharing()) { MessageSharing.OFF -> R.string.share_messages_off; MessageSharing.ASK -> R.string.share_messages_ask; MessageSharing.ALWAYS -> R.string.share_messages_always })
        },
        // Confirmations
        row("write_mode", R.string.label_write_mode, 0, SettingsPage.CONFIRMATIONS, R.id.radio_write_mode, listOf("notes", "undo", "confirm", "files", "save", "saving notes and changes")) { sm, _ ->
            s(if (sm.getWriteMode() == WriteMode.UNDO) R.string.write_mode_undo else R.string.write_mode_confirm)
        },
        switchRow("send_without_yes", R.string.label_send_without_yes, R.string.label_send_without_yes_summary, SettingsPage.CONFIRMATIONS, R.id.switch_send_without_yes, listOf("read back", "confirm", "countdown", "reply", "text", "send after read-back"), SettingsManager::isSendWithoutYes),
        row("cancel_window", R.string.slider_title_cancel_window, R.string.slider_summary_cancel_window, SettingsPage.CONFIRMATIONS, R.id.row_countdown, listOf("undo", "countdown", "take back", "time to cancel")) { sm, _ -> "${sm.getCountdownMs() / 1000L} s" },
        row("clear_messages", R.string.btn_clear_messages, R.string.btn_clear_messages_summary, SettingsPage.PRIVACY, R.id.btn_clear_messages, listOf("delete history", "erase", "wipe"), inState = false),
        // Display
        row("theme", R.string.settings_head_theme, 0, SettingsPage.APPEARANCE, R.id.radio_theme, listOf("dark mode", "light mode", "night", "appearance")) { sm, _ -> sm.getThemeMode().label },
        row("accent_color", R.string.settings_accent_color_title, 0, SettingsPage.APPEARANCE, R.id.accentColorRow, listOf("colour", "highlight", "orange", "blue", "green", "purple", "red", "teal")) { sm, _ -> sm.getUserAccentColor() },
        switchRow("markdown", R.string.settings_markdown_title, R.string.settings_markdown_subtitle, SettingsPage.APPEARANCE, R.id.switch_markdown_enabled, listOf("bold", "formatting", "links", "chat text", "formatted replies"), SettingsManager::isMarkdownEnabled),
        // Diagnostics
        row("log_level", R.string.label_log_detail, 0, SettingsPage.DIAGNOSTICS, R.id.dropdown_log_level, listOf("debug", "logging", "verbose")) { sm, _ -> DiagLevel.fromStored(sm.getLogLevel()).label },
        row("tts_text_mode", R.string.label_tts_substitution_mode, 0, SettingsPage.DIAGNOSTICS, R.id.dropdown_tts_substitution_mode, listOf("pronunciation", "symbols", "read aloud", "markdown rules", "how text is read aloud")) { sm, _ ->
            s(when (sm.getTtsSubstitutionMode()) { SettingsManager.TTS_MODE_NONE -> R.string.tts_mode_none; SettingsManager.TTS_MODE_SPEECH_MARKDOWN -> R.string.tts_mode_speechmarkdown; else -> R.string.tts_mode_custom })
        },
    )

    /** Phone commands & camera (its own screen): one row per switchable command, the music app, the open-apps list, watch mode. */
    private fun commandRows(): List<Row> {
        val page = SettingsPage.PHONE_COMMANDS
        val commands = PhoneCommand.entries.filter { it.switchable }.map { c ->
            Row("command_${c.id}", c.title, c.description, page, 0, listOf("phone command", "voice command", c.spoken, "turn on", "turn off"), true) { sm, _ -> onOff(c !in sm.getCommandsOff()) }
        }
        val extra = listOf(
            row("music_app", R.string.music_app_title, R.string.music_app_summary, page, 0, listOf("player", "spotify", "youtube music", "play command", "default player")) { sm, apps ->
                val pkg = sm.getMusicApp()
                if (pkg.isEmpty()) s(R.string.music_app_auto) else apps.firstOrNull { it.pkg == pkg }?.label ?: pkg
            },
            row("open_apps", R.string.open_apps_title, R.string.open_apps_summary, page, 0, listOf("permission", "allow", "access", "grant", "launch", "which apps", "allowed")) { sm, apps ->
                OpenAppsChoices.summary(apps, sm.getAssistantOpenApps())
            },
            row("watch_remarks", R.string.watch_style_title, R.string.watch_style_summary, page, 0, listOf("camera", "watch", "silent", "quiet watch mode", "remarks", "speak")) { sm, _ -> s(when (sm.getWatchRemarks()) { WatchRemarks.ASK -> R.string.watch_remarks_ask; WatchRemarks.IMPORTANT -> R.string.watch_remarks_important; WatchRemarks.CHANGES -> R.string.watch_remarks_changes }) },
            switchRow("shutter_sound", R.string.label_shutter_sound, R.string.label_shutter_sound_summary, page, 0, listOf("camera", "picture taken", "photo signal", "click"), SettingsManager::isShutterSound),
            switchRow("shutter_vibrate", R.string.label_shutter_vibrate, R.string.label_shutter_vibrate_summary, page, 0, listOf("camera", "picture taken", "photo signal", "buzz", "haptic"), SettingsManager::isShutterVibrate),
            switchRow("boxes_follow", R.string.label_boxes_follow, R.string.label_boxes_follow_summary, page, 0, listOf("camera", "tracking", "overlay", "boxes follow the item"), SettingsManager::isCameraBoxesFollow),
            row("snooze_minutes", R.string.slider_title_snooze, R.string.slider_summary_snooze, page, 0, listOf("alarm", "snooze", "how long")) { sm, _ -> "${sm.getSnoozeMinutes()} min" },
            row("alarm_ring_minutes", R.string.slider_title_alarm_ring, R.string.slider_summary_alarm_ring, page, 0, listOf("alarm", "ring", "how long", "stops ringing")) { sm, _ -> "${sm.getAlarmRingMinutes()} min" },
            row("alarm_sound", R.string.alarm_sound_title, R.string.alarm_sound_summary, page, 0, listOf("alarm", "ringtone", "alarm tone", "silent alarm")) { sm, _ -> s(when (sm.getAlarmSound()) { null -> R.string.alarm_sound_default; "" -> R.string.alarm_sound_silent; else -> R.string.alarm_sound_chosen }) },
            switchRow("alarm_vibrate", R.string.alarm_vibrate_title, R.string.alarm_vibrate_summary, page, 0, listOf("alarm", "vibration", "buzz", "haptic"), SettingsManager::isAlarmVibrate),
            row("watch_interval", R.string.slider_title_watch_interval, R.string.slider_summary_watch_interval, page, 0, listOf("camera", "how often", "frames", "watch interval")) { sm, _ -> "${sm.getWatchIntervalSec()} s" },
        )
        return commands + extra
    }

    /** Rows the search and voice lookups use (everything, including buttons and secrets' labels). */
    fun items(): List<SettingsSearch.Item> = rows().map { it.item() }

    /** The `settings` section of the phone state: no secrets, no buttons. [apps] labels the music app and the open-apps list. */
    fun snapshot(sm: SettingsManager, apps: List<AppEntry>): List<PhoneState.Setting> = rows().filter { it.inState }.map { r ->
        // A value that fails stays in the state as "unknown" rather than going missing.
        try { PhoneState.Setting(r.key, r.label, s(r.page.title), r.value(sm, apps)) } catch (e: Exception) {
            app.wakelark.util.AppLogger.w("SettingsCatalog", "setting ${r.key} value failed: ${e.message}")
            PhoneState.Setting(r.key, r.label, s(r.page.title), "unknown")
        }
    }
}

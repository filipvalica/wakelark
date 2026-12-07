package app.wakelark.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.util.UUID

/**
 * Settings manager using EncryptedSharedPreferences, so the optional API token is stored
 * encrypted. Install-specific defaults (server address, diagnostics upload) come from
 * BuildConfig, which reads the gitignored local.properties; a clean checkout has none.
 */
class SettingsManager(context: Context) {
    companion object {
        private const val PREFS_NAME = "wakelark_settings"
        /** Stored key kept from the gateway era so existing installs keep their token. */
        private const val KEY_API_TOKEN = "gateway_token"
        private const val KEY_SERVER_URL = "server_url"
        /** Legacy host + port fields, read once when [KEY_SERVER_URL] is unset. */
        private const val KEY_LEGACY_HOST = "beelink_ip"
        private const val KEY_LEGACY_PORT = "beelink_port"
        private const val KEY_SPOKEN_CUES = "spoken_cues"
        /** Tones / Spoken / Off (CueMode), derived from [KEY_SPOKEN_CUES] and the role sounds until chosen. */
        private const val KEY_CUE_MODE = "cue_mode"
        /** Light / Dark / Match phone (ThemeMode); [KEY_DARK_MODE] is the boolean it migrates from. */
        private const val KEY_THEME_MODE = "theme_mode"
        /** Tones, not words, for the listening, thinking and stopped cues. Installs that saved the switch keep their choice. */
        const val SPOKEN_CUES_DEFAULT = false
        private const val KEY_TIME_FORMAT = "pref_time_format"
        private const val KEY_UNITS = "pref_units"
        private const val KEY_REPLY_LENGTH = "pref_reply_length"
        private const val KEY_READ_ALOUD = "read_messages_aloud"
        private const val KEY_READ_APPS_OFF = "read_apps_off"
        private const val KEY_MESSAGE_APPS_SEEN = "message_apps_seen"
        private const val KEY_SHOW_MESSAGE_TEXT = "show_message_text"
        private const val KEY_SEND_WITHOUT_YES = "send_without_yes"
        private const val KEY_MARK_READ = "mark_read_after_reading"
        private const val KEY_WATCH_INTERVAL = "camera_watch_interval_s"
        private const val KEY_WATCH_QUIET = "camera_watch_quiet"
        private const val KEY_WATCH_REMARKS = "camera_watch_remarks"
        private const val KEY_CAMERA_BOXES_FOLLOW = "camera_boxes_follow"
        private const val KEY_SHUTTER_SOUND = "camera_shutter_sound"
        private const val KEY_SHUTTER_VIBRATE = "camera_shutter_vibrate"
        private const val KEY_CAMERA_SAVE_COPY = "camera_save_copy"
        private const val KEY_TELL_PHONE_ACTIONS = "tell_phone_actions"
        private const val KEY_SHARE_ALARMS_TIMERS = "share_alarms_timers"
        private const val KEY_SHARE_SETTINGS = "share_settings"
        private const val KEY_SHARE_CONTACTS = "share_contacts"
        private const val KEY_ASSISTANT_PERSONALITY = "assistant_personality"
        private const val KEY_ABOUT_ME = "about_me"
        private const val KEY_WAKE_ON_DEVICE = "wake_on_device"
        private const val KEY_WAKE_FILTER = "wake_filter"
        private const val KEY_WAKE_FILTER_MODE = "wake_filter_mode"
        /** Written by the Interrupting row (settings page, lane A); read here with a fallback to talk_over. */
        private const val KEY_INTERRUPT_MODE = "interrupt_mode"
        private const val KEY_BARGE_IN = "barge_in"
        private const val KEY_DIAG_UPLOAD = "diag_upload"
        private const val KEY_SHARE_MESSAGES = "share_messages"
        private const val KEY_SHARED_MESSAGES_EVER = "share_messages_ever"
        /** Three-way mode (MessageSharing); [KEY_SHARE_MESSAGES] is the older on/off switch it migrates from. */
        private const val KEY_MESSAGE_SHARING = "message_sharing"
        /** Settings "When I ask": the phone's own 24 h of messages (texts/LocalInbox), JSON. */
        private const val KEY_RECENT_MESSAGES = "recent_messages"
        private const val KEY_FIRST_RUN = "first_run"
        /** Settings, Phone commands (commands/PhoneCommands.kt): the ids switched off, comma-separated. */
        private const val KEY_COMMANDS_OFF = "phone_commands_off"
        /** "Remember where I parked" (parking/ParkingSpot.kt), one line; encrypted here because it is a location. */
        private const val KEY_PARKING_SPOT = "parking_spot"
        /** The guided setup reached its last page (setup/SetupActivity). Not [KEY_FIRST_RUN], which MainActivity clears on its first paint. */
        private const val KEY_SETUP_DONE = "setup_done"
        private const val KEY_WAKE_WORD_MODEL = "wake_word_model"
        private const val KEY_WAKE_PHRASE = "wake_phrase"
        private const val KEY_ASSISTANT_NAME = "assistant_name"
        private const val KEY_API_TIMEOUT = "api_timeout_seconds"
        private const val KEY_TTS_SPEECH_RATE = "tts_speech_rate"
        private const val KEY_TTS_PITCH = "tts_pitch"
        private const val KEY_TTS_VOICE_NAME = "tts_voice_name"
        private const val KEY_TTS_LANGUAGE = "tts_language"
        private const val KEY_WAKE_WORD_SENSITIVITY = "wake_word_sensitivity"
        private const val KEY_SILENCE_TIMEOUT = "silence_timeout_seconds"
        private const val KEY_SEND_WAIT_MS = "send_wait_ms"
        private const val KEY_ANSWER_PAUSE_MS = "answer_pause_ms"
        private const val KEY_WORD_FIXES = "word_fixes"
        private const val KEY_TASKS_SORT = "tasks_sort"
        private const val KEY_CALENDAR_EXCLUDE = "calendar_exclude_notes"
        private const val KEY_VOICE_BUTTON = "voice_button"
        private const val KEY_COUNTDOWN_MS = "send_countdown_ms"
        private const val KEY_MIC_GAIN = "mic_gain"
        private const val KEY_MARKDOWN_ENABLED = "markdown_enabled"
        private const val KEY_DARK_MODE = "key_dark_mode"
        private const val KEY_LOG_LEVEL = "log_level"
        private const val KEY_WRITE_MODE = "write_mode"
        private const val KEY_VOICE_MODE_ENABLED = "voice_mode_enabled"
        private const val KEY_WAKE_SOUND = "wake_sound"
        private const val KEY_TICK_SOUND = "tick_sound"
        private const val KEY_END_SOUND = "end_sound"
        private const val KEY_STT_ACCEPTED_SOUND = "stt_accepted_sound"
        private const val KEY_CUE_VOLUME = "cue_volume"
        /** Last completed OpenResponses response id (for `previous_response_id` on the next request). */
        private const val KEY_PREVIOUS_RESPONSE_ID = "previous_response_id"
        /** OpenResponses `user` field — stable per install unless user starts a new session. */
        private const val KEY_OPENRESPONSES_USER = "openresponses_user"
        private const val KEY_HELD_PREVIOUS_RESPONSE_ID = "test_held_previous_response_id"
        private const val KEY_HELD_OPENRESPONSES_USER = "test_held_openresponses_user"
        /** Where spoken reminders are kept: "phone" (default) or "server" (timers/ReminderDelivery). */
        private const val KEY_REMINDER_DELIVERY = "reminder_delivery"
        /** "Share my location with the assistant" (location/LocationHeader), default off. */
        private const val KEY_SHARE_LOCATION = "share_location"
        /** "Music app" (PhoneCommandsActivity): a package name, empty or missing for Automatic. */
        private const val KEY_MUSIC_APP = "music_app"
        /** "Apps the assistant can open" (PhoneCommandsActivity): package names, comma separated, empty by default. */
        private const val KEY_ASSISTANT_OPEN_APPS = "assistant_open_apps"
        private const val KEY_KEEP_LISTENING = "keep_listening"
        private const val KEY_KEEP_LISTENING_SECONDS = "keep_listening_seconds"
        // Three limits that were constants, and the one-shot Patience move.
        private const val KEY_SNOOZE_MINUTES = "snooze_minutes"
        private const val KEY_ALARM_RING_MINUTES = "alarm_ring_minutes"
        private const val KEY_ALARM_SOUND = "alarm_sound"
        private const val KEY_ALARM_VIBRATE = "alarm_vibrate"
        private const val KEY_HELD_REPLY_MINUTES = "held_reply_minutes"
        private const val KEY_V61_PAUSE_MOVED = "v61_pause_moved"
        // Sleep timer (service/SleepTimer) and the time it counts from (elapsed realtime of the last wake or arming).
        private const val KEY_SLEEP_TIMER_MINUTES = "sleep_timer_minutes"
        private const val KEY_SLEEP_FROM = "sleep_from_elapsed"
        val SNOOZE_RANGE = 1..30
        val RING_RANGE = 1..30
        val HELD_RANGE = 5..60
        const val KEY_TTS_SUBSTITUTION_MODE = "tts_substitution_mode"
        const val KEY_USER_ACCENT_COLOR = "user_accent_color"
        /** "Location for the assistant" (location/LocationMode): send, ask, none, fixed. Absent: migrated from [KEY_SHARE_LOCATION]. */
        private const val KEY_LOCATION_MODE = "location_mode"
        /** The fixed place picked on the map (location/FixedPlace), stored as text so no precision is lost. */
        private const val KEY_FIXED_LAT = "fixed_place_lat"
        private const val KEY_FIXED_LON = "fixed_place_lon"
        private const val KEY_FIXED_LABEL = "fixed_place_label"

        /** The keys VoiceService.refreshRuntimeSettings reads: a change to one of them tells the running service. */
        val SERVICE_KEYS = setOf(
            KEY_SERVER_URL, KEY_LEGACY_HOST, KEY_API_TOKEN, KEY_WAKE_PHRASE, KEY_ASSISTANT_NAME, KEY_WORD_FIXES, KEY_CALENDAR_EXCLUDE, KEY_API_TIMEOUT,
            KEY_MARKDOWN_ENABLED, KEY_TTS_SPEECH_RATE, KEY_TTS_PITCH, KEY_TTS_VOICE_NAME, KEY_TTS_LANGUAGE, KEY_SILENCE_TIMEOUT,
            KEY_SEND_WAIT_MS, KEY_COUNTDOWN_MS, KEY_ANSWER_PAUSE_MS, KEY_CUE_VOLUME, KEY_CUE_MODE, KEY_SPOKEN_CUES, KEY_INTERRUPT_MODE,
            KEY_WAKE_SOUND, KEY_TICK_SOUND, KEY_END_SOUND, KEY_STT_ACCEPTED_SOUND, KEY_WAKE_WORD_SENSITIVITY, KEY_WAKE_ON_DEVICE,
            KEY_BARGE_IN, "talk_over", KEY_VOICE_BUTTON, "wake_clips", KEY_DIAG_UPLOAD, KEY_WRITE_MODE, KEY_SLEEP_TIMER_MINUTES,
            // Here so the test rig's `set` reaches them and the service logs "Settings applied"; the state sync reads them itself.
            KEY_SHARE_ALARMS_TIMERS, KEY_SHARE_SETTINGS, KEY_SHARE_CONTACTS, KEY_ASSISTANT_PERSONALITY, KEY_ABOUT_ME,
        )

        /** What `setForTest` types a never-written key by. */
        private val UNSET_DEFAULTS: Map<String, Any> = mapOf(
            KEY_CALENDAR_EXCLUDE to "", KEY_SHARE_ALARMS_TIMERS to true, KEY_SHARE_SETTINGS to true, KEY_SHARE_CONTACTS to false,
            KEY_ASSISTANT_PERSONALITY to "", KEY_ABOUT_ME to "",
        )

        // Default accent color: warm orange
        const val DEFAULT_ACCENT_COLOR = "#C75C1A"

        // 6 color preset hex values
        val ACCENT_COLOR_PRESETS = listOf(
            "#C75C1A",  // Orange
            "#1565C0",  // Blue
            "#2E7D32",  // Green
            "#7B1FA2",  // Purple
            "#C62828",  // Red
            "#00838F"   // Teal
        )

        // Mode values for TTS text substitution:
        // 0 = None (pass raw text), 1 = Custom Rules (sanitizeForTts), 2 = SpeechMarkdown
        const val TTS_MODE_NONE = 0
        const val TTS_MODE_CUSTOM_RULES = 1
        const val TTS_MODE_SPEECH_MARKDOWN = 2

        private const val DEFAULT_API_TOKEN = ""
        private const val DEFAULT_WAKE_WORD_MODEL = "hey_jarvis.onnx"
        // Cue sound defaults and choices live in CueRole (settings/CueSounds.kt).

        private val SCHEME = Regex("^(https?)://", RegexOption.IGNORE_CASE)

        /**
         * Decide scheme + assemble the base URL. PURE -- no Context, no prefs.
         *
         * The trap this exists to close: a home server usually speaks plain HTTP
         * on the LAN or tailnet, so defaulting every unprefixed host to https
         * yields an https request to an http server and the app cannot connect.
         *
         * Order: an explicit scheme the user typed always wins; otherwise a
         * private, loopback or tailnet address (CGNAT 100.64.0.0/10, *.ts.net)
         * means http, and everything else stays https.
         */
        fun resolveBaseUrl(rawIpIn: String, portIn: String): String {
            val rawIp = rawIpIn.trim()
            val port = portIn.trim()

            // One case-insensitive match both picks and strips the scheme: phone keyboards type "Http://".
            val typed = SCHEME.find(rawIp)?.groupValues?.get(1)?.lowercase()
            val host = rawIp.replace(SCHEME, "").trimEnd('/')
            val scheme = typed ?: if (isPrivateHost(host)) "http" else "https"

            return when {
                host.isBlank() -> ""
                host.contains(":") -> "$scheme://$host"      // IPv6 / host already carrying a port
                port.isNotBlank() -> "$scheme://$host:$port"
                else -> "$scheme://$host"
            }
        }

        /** RFC1918, loopback, bare localhost, CGNAT 100.64.0.0/10 (Tailscale) and *.ts.net. Anything else is treated as public. */
        fun isPrivateHost(host: String): Boolean {
            val h = host.substringBefore('/').substringBefore(':').lowercase()
            if (h == "localhost") return true
            if (h.endsWith(".ts.net")) return true
            val o = h.split(".")
            if (o.size != 4 || o.any { it.toIntOrNull() == null }) return false
            val a = o[0].toInt()
            val b = o[1].toInt()
            return when {
                a == 10 || a == 127 -> true
                a == 192 && b == 168 -> true
                a == 172 && b in 16..31 -> true
                a == 100 && b in 64..127 -> true
                else -> false
            }
        }

        @Volatile
        private var instance: SettingsManager? = null

        fun getInstance(context: Context): SettingsManager {
            return instance ?: synchronized(this) {
                instance ?: SettingsManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val prefs: SharedPreferences
    private val appContext: Context = context.applicationContext ?: context

    init {
        prefs = try {
            // Try encrypted prefs first (Android Keystore-backed)
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Exception) {
            // A separate file: PREFS_NAME holds the encrypted entries under encrypted key names, so reading it plain returns only defaults.
            app.wakelark.util.AppLogger.e("Settings", "encrypted settings unavailable, using plain prefs", e)
            context.getSharedPreferences(PREFS_NAME + "_plain", Context.MODE_PRIVATE)
        }
        keepEarlierDefaults()
        movePatiencePause()
    }

    /**
     * An install that predates the current defaults keeps the theme (dark) and log detail (verbose) it was
     * running on by default: the old effective value is stored once (UpgradeDefaults).
     */
    private fun keepEarlierDefaults() {
        if (prefs.getBoolean(UpgradeDefaults.KEY_CHECKED, false)) return
        val keys = try { prefs.all.keys.toSet() } catch (e: Exception) { app.wakelark.util.AppLogger.w("Settings", "upgrade check deferred: ${e.message}"); return }
        val plan = UpgradeDefaults.plan(keys)
        val e = prefs.edit().putBoolean(UpgradeDefaults.KEY_CHECKED, true).putBoolean(UpgradeDefaults.KEY_UPGRADED, plan.upgraded)
        if (plan.darkTheme) e.putBoolean(KEY_DARK_MODE, true)
        if (plan.verboseLog) e.putInt(KEY_LOG_LEVEL, app.wakelark.util.AppLogger.DEBUG)
        e.apply()
    }

    /** Once: the old Normal or Relaxed numbers move to the new pause ([Patience.movedPauseMs]). */
    private fun movePatiencePause() {
        if (prefs.getBoolean(KEY_V61_PAUSE_MOVED, false)) return
        val e = prefs.edit().putBoolean(KEY_V61_PAUSE_MOVED, true)
        if (prefs.contains(KEY_ANSWER_PAUSE_MS)) Patience.movedPauseMs(getSilenceTimeout(), getSendWaitMs(), getAnswerPauseMs())?.let { e.putLong(KEY_ANSWER_PAUSE_MS, it) }
        e.apply()
    }

    /** This install ran a version from before the defaults changed (see [UpgradeDefaults]). */
    fun isUpgradedInstall(): Boolean = prefs.getBoolean(UpgradeDefaults.KEY_UPGRADED, false)

    fun setApiToken(token: String) = prefs.edit().putString(KEY_API_TOKEN, token).apply()
    fun getApiToken(): String = prefs.getString(KEY_API_TOKEN, DEFAULT_API_TOKEN) ?: DEFAULT_API_TOKEN

    /** What the user typed: a host, host:port or full URL. Blank until configured. */
    fun getServerAddress(): String {
        prefs.getString(KEY_SERVER_URL, null)?.let { return it }
        val legacyHost = prefs.getString(KEY_LEGACY_HOST, "")?.trim().orEmpty()
        if (legacyHost.isNotBlank()) {
            val port = prefs.getString(KEY_LEGACY_PORT, "")?.trim().orEmpty()
            return if (port.isNotBlank() && !legacyHost.replace(SCHEME, "").contains(":"))
                "$legacyHost:$port" else legacyHost
        }
        return app.wakelark.BuildConfig.DEFAULT_SERVER_URL
    }

    fun setServerAddress(address: String) = prefs.edit().putString(KEY_SERVER_URL, address.trim()).apply()

    /**
     * The address the user saved (or the legacy host fields), without BuildConfig's default:
     * SetupGate (setup/SetupSteps.kt) needs to tell "configured" from "a personal build's default".
     */
    fun getStoredServerAddress(): String =
        prefs.getString(KEY_SERVER_URL, null) ?: prefs.getString(KEY_LEGACY_HOST, "")?.trim().orEmpty()

    /** Full base URL of the server, scheme decided by [resolveBaseUrl]. Blank when not configured. */
    fun getServerUrl(): String = resolveBaseUrl(getServerAddress(), "")

    /** Spoken status cues ("Listening", "Thinking") instead of tones. */
    fun isSpokenCues(): Boolean = getCueMode() == CueMode.SPOKEN

    /**
     * Cue style: tones, spoken words or off (CueMode). The additive key `cue_mode` is derived
     * from the older keys until the user chooses; the spoken-cues switch follows every choice.
     * Off is applied in the sound getters below, so the four sound choices survive it.
     */
    fun getCueMode(): CueMode = CueMode.derive(
        prefs.getString(KEY_CUE_MODE, null), prefs.getBoolean(KEY_SPOKEN_CUES, SPOKEN_CUES_DEFAULT),
        listOf(rawSound(CueRole.WAKE), rawSound(CueRole.TICK), rawSound(CueRole.END), rawSound(CueRole.STT_ACCEPTED)))
    fun setCueMode(mode: CueMode) = prefs.edit().putString(KEY_CUE_MODE, mode.stored).putBoolean(KEY_SPOKEN_CUES, mode == CueMode.SPOKEN).apply()
    private fun sound(role: CueRole): String = if (getCueMode() == CueMode.OFF) CueSounds.NONE else rawSound(role)
    private fun rawSound(role: CueRole): String = CueSounds.resolve(role, prefs.getString(soundKey(role), null))
    private fun soundKey(role: CueRole) = when (role) {
        CueRole.WAKE -> KEY_WAKE_SOUND
        CueRole.TICK -> KEY_TICK_SOUND
        CueRole.END -> KEY_END_SOUND
        CueRole.STT_ACCEPTED -> KEY_STT_ACCEPTED_SOUND
    }
    /** The sound picked for [role] whatever the cue style: the picker shows this, playback uses the getters below. */
    fun getPickedSound(role: CueRole): String = rawSound(role)

    /**
     * Wake phrase heard by the on-device keyword model (default) or by Google speech
     * recognition. The Google one pauses other audio every few seconds; it stays as the
     * fallback, and for wake phrases the on-device model cannot spot.
     */
    fun isWakeOnDevice(): Boolean = prefs.getBoolean(KEY_WAKE_ON_DEVICE, true)
    fun setWakeOnDevice(enabled: Boolean) = prefs.edit().putBoolean(KEY_WAKE_ON_DEVICE, enabled).apply()
    /**
     * Road-noise filter: Auto (default, on for a car or Bluetooth hands-free route), On or Off.
     * New key `wake_filter_mode`, derived from the old `wake_filter` switch on first read.
     * UI needed: an Auto / On / Off row on the Wake page (Advanced), calling [setWakeFilterMode].
     */
    fun getWakeFilterMode(): app.wakelark.audio.WakeFilterMode = app.wakelark.audio.WakeFilterMode.derive(
        prefs.getString(KEY_WAKE_FILTER_MODE, null), prefs.contains(KEY_WAKE_FILTER), prefs.getBoolean(KEY_WAKE_FILTER, false))
    fun setWakeFilterMode(mode: app.wakelark.audio.WakeFilterMode) = prefs.edit()
        .putString(KEY_WAKE_FILTER_MODE, mode.name.lowercase())
        .putBoolean(KEY_WAKE_FILTER, mode == app.wakelark.audio.WakeFilterMode.ON).apply()
    /** The Interrupting choice ("auto", "talk", "wake", "off") when the settings page writes one; null otherwise (see InterruptPolicy). */
    fun getInterruptModeRaw(): String? = prefs.getString(KEY_INTERRUPT_MODE, null)
    fun getInterruptMode(): app.wakelark.service.InterruptPolicy.Mode =
        app.wakelark.service.InterruptPolicy.resolve(getInterruptModeRaw(), isTalkOver(), isBargeIn())
    fun isBargeIn(): Boolean = prefs.getBoolean(KEY_BARGE_IN, true)
    /**
     * Interrupting (InterruptMode): auto / talk / wake / off. Derived from [isBargeIn] and
     * [isTalkOver] until chosen. Choosing writes both switches too, so Auto is the switches
     * (on, on) plus `interrupt_mode=auto`, which VoiceService reads (InterruptPolicy) to narrow talk-over in noise.
     */
    fun getInterruptChoice(): InterruptMode = InterruptMode.derive(getInterruptModeRaw(), isBargeIn(), isTalkOver())
    fun setInterruptChoice(mode: InterruptMode) = prefs.edit()
        .putString(KEY_INTERRUPT_MODE, mode.stored).putBoolean(KEY_BARGE_IN, mode.bargeIn).putBoolean("talk_over", mode.talkOver).apply()
    /** Opt-in: post the audio around each wake to the server for wake tuning (diag/WakeClips). */
    fun isWakeClips(): Boolean = prefs.getBoolean("wake_clips", false)
    fun setWakeClips(enabled: Boolean) = prefs.edit().putBoolean("wake_clips", enabled).apply()
    /** Interrupt by just talking over the reply (earbuds or car only). Needs [isBargeIn]. */
    fun isTalkOver(): Boolean = prefs.getBoolean("talk_over", true)

    /**
     * Send the app's debug log to the server's `/v1/diag` every 20 s. Off unless the build
     * turns it on (local.properties `voice.diagUpload=true`) or the user does in Diagnostics.
     */
    fun isDiagUpload(): Boolean = prefs.getBoolean(KEY_DIAG_UPLOAD, app.wakelark.BuildConfig.DIAG_UPLOAD_DEFAULT)
    fun setDiagUpload(enabled: Boolean) = prefs.edit().putBoolean(KEY_DIAG_UPLOAD, enabled).apply()

    /**
     * Where incoming messages may go (MessageSharing). Off by default: other users of an
     * open-source app will not expect message text to leave the phone.
     * An older install has only the switch: on reads as ALWAYS, off as OFF.
     * [wasShareMessages] stays true once ALWAYS has been on, so "Clear message history"
     * knows the server may hold a copy.
     */
    fun getMessageSharing(): MessageSharing =
        MessageSharing.fromStored(prefs.getString(KEY_MESSAGE_SHARING, null), prefs.getBoolean(KEY_SHARE_MESSAGES, false))
    fun setMessageSharing(mode: MessageSharing) {
        // The old switch key follows too, so going back to an older build keeps the closest behaviour.
        val e = prefs.edit().putString(KEY_MESSAGE_SHARING, mode.stored).putBoolean(KEY_SHARE_MESSAGES, mode == MessageSharing.ALWAYS)
        if (mode == MessageSharing.ALWAYS) e.putBoolean(KEY_SHARED_MESSAGES_EVER, true)
        e.apply()
    }

    /** ALWAYS: each message goes to the server's /v1/inbox at arrival (InboxUploader), and x-share-messages is 1. */
    fun isShareMessages(): Boolean = getMessageSharing() == MessageSharing.ALWAYS

    /**
     * The messages kept for "When I ask". In these encrypted prefs, not a plain file, because
     * they hold message text (the seen-list in MessageListener is plain: hashes only).
     */
    fun getRecentMessages(): String? = prefs.getString(KEY_RECENT_MESSAGES, null)
    fun setRecentMessages(json: String?) = prefs.edit().apply {
        if (json.isNullOrEmpty()) remove(KEY_RECENT_MESSAGES) else putString(KEY_RECENT_MESSAGES, json)
    }.apply()

    /** The phone commands switched off; read on every utterance, so a switch takes effect at once. */
    fun getCommandsOff(): Set<app.wakelark.commands.PhoneCommand> =
        app.wakelark.commands.PhoneCommand.offFrom(prefs.getString(KEY_COMMANDS_OFF, null))
    /** Replaces the whole off-set at once (a family switch in Phone commands). */
    fun setCommandsOff(off: Set<app.wakelark.commands.PhoneCommand>) =
        prefs.edit().putString(KEY_COMMANDS_OFF, app.wakelark.commands.PhoneCommand.store(off)).apply()
    fun setCommandOn(c: app.wakelark.commands.PhoneCommand, on: Boolean) = setCommandsOff(getCommandsOff().let { if (on) it - c else it + c })

    fun getMusicApp(): String = prefs.getString(KEY_MUSIC_APP, null).orEmpty()
    fun setMusicApp(pkg: String) = prefs.edit().apply { if (pkg.isEmpty()) remove(KEY_MUSIC_APP) else putString(KEY_MUSIC_APP, pkg) }.apply()

    fun getAssistantOpenApps(): Set<String> =
        (prefs.getString(KEY_ASSISTANT_OPEN_APPS, null) ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    fun setAssistantOpenApps(pkgs: Set<String>) = prefs.edit().apply {
        if (pkgs.isEmpty()) remove(KEY_ASSISTANT_OPEN_APPS) else putString(KEY_ASSISTANT_OPEN_APPS, pkgs.sorted().joinToString(","))
    }.apply()

    /** Tells [l] about every settings change (state/PhoneStateSync); the caller keeps a reference, the platform holds it weakly. */
    fun registerChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = prefs.registerOnSharedPreferenceChangeListener(l)
    fun unregisterChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = prefs.unregisterOnSharedPreferenceChangeListener(l)

    fun getParkingSpot(): String? = prefs.getString(KEY_PARKING_SPOT, null)
    fun setParkingSpot(line: String?) = prefs.edit().apply {
        if (line.isNullOrEmpty()) remove(KEY_PARKING_SPOT) else putString(KEY_PARKING_SPOT, line)
    }.apply()

    fun wasShareMessages(): Boolean = prefs.getBoolean(KEY_SHARED_MESSAGES_EVER, false)
    /** After a confirmed server delete with sharing off, nothing is left there to clear. */
    fun forgetSharedMessages() = prefs.edit().putBoolean(KEY_SHARED_MESSAGES_EVER, false).apply()

    fun setFirstRunDone() = prefs.edit().putBoolean(KEY_FIRST_RUN, false).apply()
    fun isFirstRun(): Boolean = prefs.getBoolean(KEY_FIRST_RUN, true)

    fun isSetupDone(): Boolean = prefs.getBoolean(KEY_SETUP_DONE, false)
    fun setSetupDone() = prefs.edit().putBoolean(KEY_SETUP_DONE, true).apply()

    /** The token is optional, so only the server address gates a send. */
    fun isConfigured(): Boolean = getServerUrl().isNotBlank()

    fun getWakeWordModel(): String = prefs.getString(KEY_WAKE_WORD_MODEL, DEFAULT_WAKE_WORD_MODEL) ?: DEFAULT_WAKE_WORD_MODEL

    /** The assistant's name ([AssistantName]); [AssistantName.DEFAULT] until the user sets one. */
    fun getAssistantName(): String =
        prefs.getString(KEY_ASSISTANT_NAME, null)?.let { AssistantName.clean(it) } ?: AssistantName.DEFAULT

    /**
     * Saves a new name if it is one ([AssistantName.clean]); false leaves everything as it was.
     * A wake phrase that was "hey <old name>" follows the rename, so the new name wakes the app.
     */
    fun setAssistantName(raw: String): Boolean {
        val name = AssistantName.clean(raw) ?: return false
        val old = getAssistantName()
        prefs.edit()
            .putString(KEY_ASSISTANT_NAME, name)
            .putString(KEY_WAKE_PHRASE, AssistantName.phraseAfterRename(getWakePhrase(), old, name))
            .apply()
        AssistantName.current = name
        return true
    }

    fun setWakePhrase(phrase: String) = prefs.edit().putString(KEY_WAKE_PHRASE, phrase.trim()).apply()
    /**
     * A blank phrase means "Hey <name>", not the literal "Hey Isaac": a user named Max who
     * cleared the field woke on "hey isaac" only. For the default name
     * both are "Hey Isaac".
     */
    fun getWakePhrase(): String = prefs.getString(KEY_WAKE_PHRASE, null)?.trim().orEmpty().ifBlank { AssistantName.wakePhrase(getAssistantName()) }

    fun setApiTimeout(seconds: Int) = prefs.edit().putInt(KEY_API_TIMEOUT, seconds).apply()
    fun getApiTimeout(): Int = prefs.getInt(KEY_API_TIMEOUT, 30)

    fun setTtsSpeechRate(rate: Float) = prefs.edit().putFloat(KEY_TTS_SPEECH_RATE, rate).apply()
    fun getTtsSpeechRate(): Float = prefs.getFloat(KEY_TTS_SPEECH_RATE, 1.0f)

    fun setTtsPitch(pitch: Float) = prefs.edit().putFloat(KEY_TTS_PITCH, pitch).apply()
    fun getTtsPitch(): Float = prefs.getFloat(KEY_TTS_PITCH, 1.0f)

    fun setTtsVoiceName(voiceName: String) = prefs.edit().putString(KEY_TTS_VOICE_NAME, voiceName).apply()
    fun getTtsVoiceName(): String = prefs.getString(KEY_TTS_VOICE_NAME, "") ?: ""

    fun setTtsLanguage(language: String) = prefs.edit().putString(KEY_TTS_LANGUAGE, language).apply()
    fun getTtsLanguage(): String = prefs.getString(KEY_TTS_LANGUAGE, "") ?: ""

    fun setWakeWordSensitivity(sensitivity: Float) = prefs.edit().putFloat(KEY_WAKE_WORD_SENSITIVITY, sensitivity).apply()
    fun getWakeWordSensitivity(): Float = prefs.getFloat(KEY_WAKE_WORD_SENSITIVITY, 0.5f)

    fun setSilenceTimeout(seconds: Int) = prefs.edit().putInt(KEY_SILENCE_TIMEOUT, seconds).apply()
    fun getSilenceTimeout(): Int = prefs.getInt(KEY_SILENCE_TIMEOUT, 15)

    /** Continuation wait after an unfinished-sounding pause; long turns use 60% of it. */
    fun setSendWaitMs(ms: Long) = prefs.edit().putLong(KEY_SEND_WAIT_MS, ms).apply()
    fun getSendWaitMs(): Long = prefs.getLong(KEY_SEND_WAIT_MS, 2500L)
    /** How long a pause may last once an answer is under way (EndpointPolicy). */
    fun setAnswerPauseMs(ms: Long) = prefs.edit().putLong(KEY_ANSWER_PAUSE_MS, ms.coerceIn(1_000L, 4_000L)).apply()
    /** The user's word list (stt/WordFixes): one word per line, or "heard = meant". */
    fun setWordFixes(list: String) = prefs.edit().putString(KEY_WORD_FIXES, list.trim()).apply()
    fun getWordFixes(): String = prefs.getString(KEY_WORD_FIXES, "") ?: ""

    /** The Tasks screen's sort (api/Tasks.SORTS): kept so it opens the way it was left. */
    fun getTasksSort(): String = prefs.getString(KEY_TASKS_SORT, "due")?.takeIf { it in app.wakelark.api.Tasks.SORTS } ?: "due"
    fun setTasksSort(by: String) = prefs.edit().putString(KEY_TASKS_SORT, by).apply()

    /** "Leave out events whose notes contain": text matched case-insensitively against an all-day event's notes; empty means no filtering. */
    fun setCalendarExclude(text: String) = prefs.edit().putString(KEY_CALENDAR_EXCLUDE, text.trim()).apply()
    fun getCalendarExclude(): String = prefs.getString(KEY_CALENDAR_EXCLUDE, "") ?: ""

    fun getAnswerPauseMs(): Long = prefs.getLong(KEY_ANSWER_PAUSE_MS, app.wakelark.stt.EndpointPolicy.DEFAULT_ANSWER_PAUSE_MS)
    /** The earbud, headset or car voice button starts the assistant (VoiceButtonActivity). */
    fun isVoiceButton(): Boolean = prefs.getBoolean(KEY_VOICE_BUTTON, true)
    fun setVoiceButton(enabled: Boolean) = prefs.edit().putBoolean(KEY_VOICE_BUTTON, enabled).apply()
    /** "Sending to Alex." / "Calling Natalie.": how long "cancel" is accepted before it goes. Default 5 s (3 s is too short to say cancel in). */
    fun setCountdownMs(ms: Long) = prefs.edit().putLong(KEY_COUNTDOWN_MS, ms.coerceIn(3_000L, 10_000L)).apply()
    fun getCountdownMs(): Long = prefs.getLong(KEY_COUNTDOWN_MS, 5_000L)

    /** Wake calibrations per listening setup ([app.wakelark.wakeword.WakeGainBook.dump]); empty when none. New key, appended. */
    fun getWakeProfiles(): String = prefs.getString("wake_profiles", "") ?: ""
    fun setWakeProfiles(text: String) = prefs.edit().putString("wake_profiles", text).apply()

    /** No longer a setting of its own; the stored value is the mic gain a new device starts with (Settings, Wake word, Devices). */
    fun setMicGain(gain: Float) = prefs.edit().putFloat(KEY_MIC_GAIN, gain).apply()
    fun getMicGain(): Float = prefs.getFloat(KEY_MIC_GAIN, 1.5f)
    /** Every audio device that connected and what was chosen for it ([app.wakelark.wakeword.DeviceBook.dump]). */
    fun getDeviceBook(): String = prefs.getString("device_book", "") ?: ""
    fun setDeviceBook(text: String) = prefs.edit().putString("device_book", text).apply()

    fun setMarkdownEnabled(enabled: Boolean) = prefs.edit().putBoolean(KEY_MARKDOWN_ENABLED, enabled).apply()
    fun isMarkdownEnabled(): Boolean = prefs.getBoolean(KEY_MARKDOWN_ENABLED, true)

    /** Theme (ThemeMode): the saved choice; else the old boolean if it was ever saved; else follow the phone. */
    fun getThemeMode(): ThemeMode = ThemeMode.resolve(
        prefs.getString(KEY_THEME_MODE, null), if (prefs.contains(KEY_DARK_MODE)) prefs.getBoolean(KEY_DARK_MODE, true) else null)
    fun setThemeMode(mode: ThemeMode) {
        val e = prefs.edit().putString(KEY_THEME_MODE, mode.stored)
        if (mode != ThemeMode.SYSTEM) e.putBoolean(KEY_DARK_MODE, mode == ThemeMode.DARK)
        e.apply()
    }
    /** The AppCompatDelegate night mode for the saved theme. */
    fun nightMode(): Int = ThemeMode.nightMode(getThemeMode())

    /** The Patience preset the three timing values match, or null (Custom). */
    fun getPatience(): Patience? = Patience.fromValues(getSilenceTimeout(), getSendWaitMs(), getAnswerPauseMs())
    fun setPatience(p: Patience) {
        setSilenceTimeout(p.replyWindowSeconds); setSendWaitMs(p.sendWaitMs); setAnswerPauseMs(p.answerPauseMs)
    }

    /**
     * Log level: -1 = NONE, 0 = ERROR, 1 = WARN, 2 = INFO, 3 = DEBUG
     * Default: 2 (INFO) so SSE events are always visible in the in-app log buffer
     */
    fun setLogLevel(level: Int) = prefs.edit().putInt(KEY_LOG_LEVEL, level).apply()
    /** Default 2 (INFO): Normal in Settings, Diagnostics. A saved choice is kept. Read through DiagLevel. */
    fun getLogLevel(): Int = app.wakelark.util.DiagLevel.fromStored(prefs.getInt(KEY_LOG_LEVEL, app.wakelark.util.AppLogger.INFO)).level

    fun setVoiceModeEnabled(enabled: Boolean) = prefs.edit().putBoolean(KEY_VOICE_MODE_ENABLED, enabled).apply()
    fun isVoiceModeEnabled(): Boolean = prefs.getBoolean(KEY_VOICE_MODE_ENABLED, false)  // default OFF — user must explicitly enable


    // Sound cue preferences (string keys map to raw resource names without extension).
    // Reads go through CueSounds.resolve so a choice whose file was removed in the
    // sound purge (end_tone, tick_click_02, ...) plays the role's default, not nothing.
    fun setWakeSound(sound: String) = prefs.edit().putString(KEY_WAKE_SOUND, sound).apply()
    fun getWakeSound(): String = sound(CueRole.WAKE)

    fun setTickSound(sound: String) = prefs.edit().putString(KEY_TICK_SOUND, sound).apply()
    fun getTickSound(): String = sound(CueRole.TICK)

    fun setEndSound(sound: String) = prefs.edit().putString(KEY_END_SOUND, sound).apply()
    fun getEndSound(): String = sound(CueRole.END)

    fun setSttAcceptedSound(sound: String) = prefs.edit().putString(KEY_STT_ACCEPTED_SOUND, sound).apply()
    fun getSttAcceptedSound(): String = sound(CueRole.STT_ACCEPTED)

    /** Cue volume multiplier: 0.0 (silent) → 1.0 (full). Default 1.0. */
    fun setCueVolume(volume: Float) = prefs.edit().putFloat(KEY_CUE_VOLUME, volume.coerceIn(0f, 1f)).apply()
    fun getCueVolume(): Float = prefs.getFloat(KEY_CUE_VOLUME, 1.0f).coerceIn(0f, 1f)

    /**
     * OpenResponses **`user`** string: a stable per-install identifier.
     * Regenerated when the user starts a new session in Settings.
     */
    fun getOrCreateOpenResponsesUser(): String =
        prefs.getString(KEY_OPENRESPONSES_USER, "")?.trim().orEmpty().ifBlank { regenerateOpenResponsesUser() }

    fun regenerateOpenResponsesUser(): String {
        val u = "android-voice:" + UUID.randomUUID().toString()
        prefs.edit().putString(KEY_OPENRESPONSES_USER, u).apply()
        return u
    }

    /**
     * The test rig's `set` (TestModeReceiver): writes one setting the voice service reads, the same SharedPreferences write a
     * slider makes, so the service's change listener runs. Not the address or the token. Null on success, else why not.
     */
    fun setForTest(key: String, raw: String): String? {
        if (key !in SERVICE_KEYS || key in setOf(KEY_SERVER_URL, KEY_LEGACY_HOST, KEY_API_TOKEN)) return "not a setting the rig may set"
        val v = app.wakelark.testmode.typedSetting(prefs.all[key] ?: UNSET_DEFAULTS[key], raw) ?: return "no stored value of that type for $key"
        prefs.edit().apply {
            when (v) { is Boolean -> putBoolean(key, v); is Int -> putInt(key, v); is Long -> putLong(key, v); is Float -> putFloat(key, v); else -> putString(key, v as String) }
        }.apply()
        return null
    }

    /** Full reset for "new conversation": new OpenResponses user, no previous response id. */
    fun clearSessionForNewConversation() {
        clearPreviousResponseId()
        regenerateOpenResponsesUser()
        app.wakelark.api.Profiles.clear("new session")
    }

    /**
     * Test mode sets the owner's conversation aside: an adb "new conversation" or a rig reply cannot replace
     * the id and user the owner's next real turn continues. Held once per test mode; [restoreConversationAfterTest]
     * puts them back when it ends, and at app start when it ended with the process.
     */
    fun holdConversationForTest() {
        if (prefs.contains(KEY_HELD_PREVIOUS_RESPONSE_ID)) return
        prefs.edit().putString(KEY_HELD_PREVIOUS_RESPONSE_ID, getPreviousResponseIdOrNull().orEmpty())
            .putString(KEY_HELD_OPENRESPONSES_USER, getOrCreateOpenResponsesUser()).apply()
    }

    /** True when a held conversation was put back. */
    fun restoreConversationAfterTest(): Boolean {
        if (!prefs.contains(KEY_HELD_PREVIOUS_RESPONSE_ID)) return false
        val prev = prefs.getString(KEY_HELD_PREVIOUS_RESPONSE_ID, "").orEmpty()
        val user = prefs.getString(KEY_HELD_OPENRESPONSES_USER, "").orEmpty()
        prefs.edit().apply {
            if (prev.isBlank()) remove(KEY_PREVIOUS_RESPONSE_ID) else putString(KEY_PREVIOUS_RESPONSE_ID, prev)
            if (user.isNotBlank()) putString(KEY_OPENRESPONSES_USER, user)
            remove(KEY_HELD_PREVIOUS_RESPONSE_ID); remove(KEY_HELD_OPENRESPONSES_USER)
        }.apply()
        return true
    }

    /** OpenResponses `previous_response_id` from the last successful stream (if any). */
    fun getPreviousResponseIdOrNull(): String? =
        prefs.getString(KEY_PREVIOUS_RESPONSE_ID, "")?.trim()?.takeIf { it.isNotBlank() }

    fun setPreviousResponseId(id: String) {
        if (id.isNotBlank()) {
            prefs.edit().putString(KEY_PREVIOUS_RESPONSE_ID, id).apply()
        }
    }

    fun clearPreviousResponseId() {
        prefs.edit().remove(KEY_PREVIOUS_RESPONSE_ID).apply()
    }

    /**
     * TTS text substitution mode.
     * 0 = None (pass raw text to TTS)
     * 1 = Custom Rules (use sanitizeForTts pipeline); the default on a fresh install, so
     *     markdown, colons and emoji are never read out raw (SPK-11)
     * 2 = SpeechMarkdown (use SpeechMarkdownConverter)
     */
    fun getTtsSubstitutionMode(): Int = prefs.getInt(KEY_TTS_SUBSTITUTION_MODE, TTS_MODE_CUSTOM_RULES)
    fun setTtsSubstitutionMode(mode: Int) = prefs.edit().putInt(KEY_TTS_SUBSTITUTION_MODE, mode).apply()

    /**
     * User-selected accent color as a hex string (e.g. "#C75C1A").
     * Falls back to DEFAULT_ACCENT_COLOR.
     */
    fun getUserAccentColor(): String = prefs.getString(KEY_USER_ACCENT_COLOR, DEFAULT_ACCENT_COLOR) ?: DEFAULT_ACCENT_COLOR
    fun setUserAccentColor(hex: String) = prefs.edit().putString(KEY_USER_ACCENT_COLOR, hex).apply()

    // -- speech presentation (SpeechPrefs) ----------------------------------

    /** "system" (follow the phone), "12h" or "24h". */
    fun getTimeFormat(): String = SpeechPrefs.cleanTime(prefs.getString(KEY_TIME_FORMAT, null))
    fun setTimeFormat(v: String) = prefs.edit().putString(KEY_TIME_FORMAT, SpeechPrefs.cleanTime(v)).apply()

    /** "system" (follow the phone's region), "metric" or "imperial". */
    fun getUnits(): String = SpeechPrefs.cleanUnits(prefs.getString(KEY_UNITS, null))
    fun setUnits(v: String) = prefs.edit().putString(KEY_UNITS, SpeechPrefs.cleanUnits(v)).apply()

    /** The time format in force: the setting, else the phone's own 12 or 24 hour choice. */
    fun is24Hour(): Boolean = SpeechPrefs.use24h(getTimeFormat(), try {
        android.text.format.DateFormat.is24HourFormat(appContext)
    } catch (_: Exception) { false })

    /** "metric" or "imperial", with "system" resolved from the phone's locale. */
    fun resolvedUnits(): String {
        val system = try {
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                val ms = android.icu.util.LocaleData.getMeasurementSystem(android.icu.util.ULocale.getDefault())
                SpeechPrefs.unitsForSystemName(when (ms) {
                    android.icu.util.LocaleData.MeasurementSystem.US -> "us"
                    android.icu.util.LocaleData.MeasurementSystem.UK -> "uk"
                    else -> "metric"
                })
            } else null
        } catch (_: Throwable) { null } ?: SpeechPrefs.unitsForLocale(java.util.Locale.getDefault())
        return SpeechPrefs.units(getUnits(), system)
    }

    /** Value of the `x-prefs` request header. */
    fun prefsHeader(): String = SpeechPrefs.header(is24Hour(), resolvedUnits(), getReplyLength().id)

    /** How long answers are by default (settings/ReplyLength). Stored as the stop's id; unknown or missing reads as Brief. */
    fun getReplyLength(): ReplyLength = ReplyLength.fromId(prefs.getString(KEY_REPLY_LENGTH, null))
    fun setReplyLength(v: ReplyLength) = prefs.edit().putString(KEY_REPLY_LENGTH, v.id).apply()

    // -- reading messages aloud (texts/ReadAloud) ---------------------------

    /** Master switch: when off, no incoming message is announced or read aloud. */
    fun isReadMessagesAloud(): Boolean = prefs.getBoolean(KEY_READ_ALOUD, true)
    fun setReadMessagesAloud(on: Boolean) = prefs.edit().putBoolean(KEY_READ_ALOUD, on).apply()

    /** Packages the user switched off. A deny list, so a newly installed messaging app is read until chosen otherwise. */
    fun getReadAppsOff(): Set<String> =
        prefs.getString(KEY_READ_APPS_OFF, "")?.split(',')?.filter { it.isNotBlank() }?.toSet().orEmpty()
    fun setReadAppsOff(packages: Set<String>) = prefs.edit().putString(KEY_READ_APPS_OFF, packages.sorted().joinToString(",")).apply()

    /** Messaging apps that have posted a message, "package|label" per line, for the per-app list. */
    fun getMessageAppsSeen(): Map<String, String> =
        prefs.getString(KEY_MESSAGE_APPS_SEEN, "")?.lines()?.mapNotNull { l ->
            val i = l.indexOf('|')
            if (i <= 0) null else l.substring(0, i) to l.substring(i + 1)
        }?.toMap().orEmpty()
    fun noteMessageApp(pkg: String, label: String) {
        val seen = getMessageAppsSeen()
        if (seen[pkg] == label) return
        val next = (seen + (pkg to label.replace('\n', ' ').replace('|', ' '))).entries.take(40)
        prefs.edit().putString(KEY_MESSAGE_APPS_SEEN, next.joinToString("\n") { "${it.key}|${it.value}" }).apply()
    }

    /** Whether the chat shows the text of incoming messages that were read aloud. */
    fun isShowMessageText(): Boolean = prefs.getBoolean(KEY_SHOW_MESSAGE_TEXT, true)
    fun setShowMessageText(on: Boolean) = prefs.edit().putBoolean(KEY_SHOW_MESSAGE_TEXT, on).apply()

    /** Opt-in and less safe: a reply goes after the countdown without a spoken yes. */
    fun isSendWithoutYes(): Boolean = prefs.getBoolean(KEY_SEND_WITHOUT_YES, false)
    fun setSendWithoutYes(on: Boolean) = prefs.edit().putBoolean(KEY_SEND_WITHOUT_YES, on).apply()

    /** Mark a message as read in its app once it has been read out to the end. */
    fun isMarkReadAfterReading(): Boolean = prefs.getBoolean(KEY_MARK_READ, true)
    fun setMarkReadAfterReading(on: Boolean) = prefs.edit().putBoolean(KEY_MARK_READ, on).apply()

    // -- writes by the assistant (settings/WriteMode) -----------------------

    /** "confirm" (ask first, the default) or "undo" (write at once, with a cancel window). */
    fun getWriteMode(): String = WriteMode.clean(prefs.getString(KEY_WRITE_MODE, null))
    fun setWriteMode(v: String) = prefs.edit().putString(KEY_WRITE_MODE, WriteMode.clean(v)).apply()

    /** Value of the `x-write-mode` request header. The undo window is the Cancel window slider. */
    fun writeModeHeader(): String = WriteMode.header(getWriteMode(), (getCountdownMs() / 1000L).toInt())
    /** Reminders on this phone, or handed to the server's hook. UI needed: see timers/ReminderDelivery. */
    fun getReminderDelivery(): app.wakelark.timers.ReminderDelivery =
        app.wakelark.timers.ReminderDelivery.fromStored(prefs.getString(KEY_REMINDER_DELIVERY, null))
    fun setReminderDelivery(d: app.wakelark.timers.ReminderDelivery) = prefs.edit().putString(KEY_REMINDER_DELIVERY, d.stored).apply()
    // -- camera mode: watch mode and live boxes (camera/WatchPolicy, camera/BoxTracker) --

    /** Seconds between frames watch mode may send (10 to 60). */
    fun getWatchIntervalSec(): Int = app.wakelark.camera.WatchPolicy.clampIntervalS(
        prefs.getInt(KEY_WATCH_INTERVAL, app.wakelark.camera.WatchPolicy.DEFAULT_INTERVAL_S))
    fun setWatchIntervalSec(seconds: Int) = prefs.edit().putInt(KEY_WATCH_INTERVAL, app.wakelark.camera.WatchPolicy.clampIntervalS(seconds)).apply()

    /** Watch mode remarks: only when asked, only for something important (the old Quiet switch, still read when nothing newer is saved), or when something changes. */
    fun getWatchRemarks(): app.wakelark.camera.WatchRemarks = app.wakelark.camera.WatchRemarks.fromStored(
        prefs.getString(KEY_WATCH_REMARKS, null), prefs.getBoolean(KEY_WATCH_QUIET, false))
    fun setWatchRemarks(r: app.wakelark.camera.WatchRemarks) = prefs.edit().putString(KEY_WATCH_REMARKS, r.id).apply()
    fun isWatchQuiet(): Boolean = getWatchRemarks() == app.wakelark.camera.WatchRemarks.IMPORTANT

    /** Boxes follow their items on the live view while the phone moves slowly; off means the answer always freezes the frame. */
    fun isCameraBoxesFollow(): Boolean = prefs.getBoolean(KEY_CAMERA_BOXES_FOLLOW, true)
    fun setCameraBoxesFollow(on: Boolean) = prefs.edit().putBoolean(KEY_CAMERA_BOXES_FOLLOW, on).apply()

    /** How a taken picture is signalled: the shutter click (on by default) and a short buzz (off by default). */
    fun isShutterSound(): Boolean = prefs.getBoolean(KEY_SHUTTER_SOUND, true)
    fun setShutterSound(on: Boolean) = prefs.edit().putBoolean(KEY_SHUTTER_SOUND, on).apply()
    fun isShutterVibrate(): Boolean = prefs.getBoolean(KEY_SHUTTER_VIBRATE, false)
    fun setShutterVibrate(on: Boolean) = prefs.edit().putBoolean(KEY_SHUTTER_VIBRATE, on).apply()

    // -- location through the assistant (location/LocationHeader) --

    /**
     * True while the phone's own fix may leave it (send when needed, or ask first). Kept for the older
     * callers; [getLocationMode] is the setting. Setting it writes the matching mode.
     */
    fun isShareLocation(): Boolean = getLocationMode().let { it == app.wakelark.location.LocationMode.SEND || it == app.wakelark.location.LocationMode.ASK }

    /** "Location for the assistant". Until a mode is chosen the old switch decides (on = send when needed, off = no access). */
    fun getLocationMode(): app.wakelark.location.LocationMode = app.wakelark.location.LocationMode.migrate(
        prefs.getString(KEY_LOCATION_MODE, null),
        if (prefs.contains(KEY_SHARE_LOCATION)) prefs.getBoolean(KEY_SHARE_LOCATION, false) else null,
    )
    /** The old switch is left as it was, so a downgrade finds its value. */
    fun setLocationMode(mode: app.wakelark.location.LocationMode) = prefs.edit().putString(KEY_LOCATION_MODE, mode.id).apply()

    /** The place picked on the map, or null when none was picked. */
    fun getFixedPlace(): app.wakelark.location.FixedPlace? = app.wakelark.location.FixedPlace.of(
        prefs.getString(KEY_FIXED_LAT, null)?.toDoubleOrNull(), prefs.getString(KEY_FIXED_LON, null)?.toDoubleOrNull(), prefs.getString(KEY_FIXED_LABEL, null))
    fun setFixedPlace(p: app.wakelark.location.FixedPlace?) = prefs.edit().apply {
        if (p == null) { remove(KEY_FIXED_LAT); remove(KEY_FIXED_LON); remove(KEY_FIXED_LABEL) }
        else { putString(KEY_FIXED_LAT, p.lat.toString()); putString(KEY_FIXED_LON, p.lon.toString()); putString(KEY_FIXED_LABEL, p.label) }
    }.apply()
    /** The phone's own command results (state/ActionLog) go to the assistant in the phone state. On: it only restores what it needs to answer "did you open it". */
    fun isTellPhoneActions(): Boolean = prefs.getBoolean(KEY_TELL_PHONE_ACTIONS, true)
    fun setTellPhoneActions(on: Boolean) = prefs.edit().putBoolean(KEY_TELL_PHONE_ACTIONS, on).apply()

    /** Privacy groups of the phone state (state/PhoneState `share`): what the assistant may read from the server's copy. */
    fun isShareAlarmsTimers(): Boolean = prefs.getBoolean(KEY_SHARE_ALARMS_TIMERS, true)
    fun setShareAlarmsTimers(on: Boolean) = prefs.edit().putBoolean(KEY_SHARE_ALARMS_TIMERS, on).apply()
    fun isShareSettings(): Boolean = prefs.getBoolean(KEY_SHARE_SETTINGS, true)
    fun setShareSettings(on: Boolean) = prefs.edit().putBoolean(KEY_SHARE_SETTINGS, on).apply()
    /** Off until the user turns it on and grants the contacts permission (Settings asks for it). */
    fun isShareContacts(): Boolean = prefs.getBoolean(KEY_SHARE_CONTACTS, false)
    fun setShareContacts(on: Boolean) = prefs.edit().putBoolean(KEY_SHARE_CONTACTS, on).apply()

    /** Free text the user writes for the assistant; both go to the server inside the phone state. Capped at [PhoneState.MAX_TEXT]. */
    fun getAssistantPersonality(): String = (prefs.getString(KEY_ASSISTANT_PERSONALITY, "") ?: "").take(app.wakelark.state.PhoneState.MAX_TEXT)
    fun setAssistantPersonality(text: String) = prefs.edit().putString(KEY_ASSISTANT_PERSONALITY, text.trim().take(app.wakelark.state.PhoneState.MAX_TEXT)).apply()
    fun getAboutMe(): String = (prefs.getString(KEY_ABOUT_ME, "") ?: "").take(app.wakelark.state.PhoneState.MAX_TEXT)
    fun setAboutMe(text: String) = prefs.edit().putString(KEY_ABOUT_ME, text.trim().take(app.wakelark.state.PhoneState.MAX_TEXT)).apply()
    /** A copy of every frame camera mode sends (and every zoomed picture) goes to Pictures/Wakelark. */
    fun isCameraSaveCopy(): Boolean = prefs.getBoolean(KEY_CAMERA_SAVE_COPY, true)
    fun setCameraSaveCopy(on: Boolean) = prefs.edit().putBoolean(KEY_CAMERA_SAVE_COPY, on).apply()

    // -- keep listening after replies (service/KeepListening) --

    /** On: after any reply or phone action the mic reopens for [getKeepListeningSeconds] without the wake word. */
    fun isKeepListening(): Boolean = prefs.getBoolean(KEY_KEEP_LISTENING, false)
    fun setKeepListening(on: Boolean) = prefs.edit().putBoolean(KEY_KEEP_LISTENING, on).apply()
    fun getKeepListeningSeconds(): Int = prefs.getInt(KEY_KEEP_LISTENING_SECONDS, app.wakelark.service.KeepListening.DEFAULT_SECONDS).coerceIn(app.wakelark.service.KeepListening.MIN_SECONDS, app.wakelark.service.KeepListening.MAX_SECONDS)
    fun setKeepListeningSeconds(seconds: Int) = prefs.edit().putInt(KEY_KEEP_LISTENING_SECONDS, seconds).apply()

    /** Snooze on a ringing alarm, minutes (was TimerManager.SNOOZE_MS, 10). */
    fun getSnoozeMinutes(): Int = prefs.getInt(KEY_SNOOZE_MINUTES, 10).coerceIn(SNOOZE_RANGE)
    fun setSnoozeMinutes(m: Int) = prefs.edit().putInt(KEY_SNOOZE_MINUTES, m.coerceIn(SNOOZE_RANGE)).apply()
    /** An unanswered alarm stops ringing after this many minutes (was AlarmRinger.MAX_RING_MS, 10). */
    fun getAlarmRingMinutes(): Int = prefs.getInt(KEY_ALARM_RING_MINUTES, 10).coerceIn(RING_RANGE)
    fun setAlarmRingMinutes(m: Int) = prefs.edit().putInt(KEY_ALARM_RING_MINUTES, m.coerceIn(RING_RANGE)).apply()
    /** The alarm sound: null is the phone's default alarm, "" is Silent, anything else a sound's uri. */
    fun getAlarmSound(): String? = prefs.getString(KEY_ALARM_SOUND, null)
    fun setAlarmSound(uri: String?) = prefs.edit().apply { if (uri == null) remove(KEY_ALARM_SOUND) else putString(KEY_ALARM_SOUND, uri) }.apply()
    fun isAlarmVibrate(): Boolean = prefs.getBoolean(KEY_ALARM_VIBRATE, true)
    fun setAlarmVibrate(on: Boolean) = prefs.edit().putBoolean(KEY_ALARM_VIBRATE, on).apply()
    /** A paused or interrupted reply is kept this many minutes for "resume" (was ReplyHold.KEEP_MS, 15). */
    fun getHeldReplyMinutes(): Int = prefs.getInt(KEY_HELD_REPLY_MINUTES, 15).coerceIn(HELD_RANGE)
    fun setHeldReplyMinutes(m: Int) = prefs.edit().putInt(KEY_HELD_REPLY_MINUTES, m.coerceIn(HELD_RANGE)).apply()
    /** Voice mode turns itself off this many minutes after the last wake (service/SleepTimer). */
    fun getSleepTimerMinutes(): Int = app.wakelark.service.SleepTimer.clamp(prefs.getInt(KEY_SLEEP_TIMER_MINUTES, app.wakelark.service.SleepTimer.DEFAULT_MINUTES))
    fun setSleepTimerMinutes(m: Int) = prefs.edit().putInt(KEY_SLEEP_TIMER_MINUTES, app.wakelark.service.SleepTimer.clamp(m)).apply()
    /** Kept so a service restart does not start the count again. 0 when never set. */
    fun getSleepFrom(): Long = prefs.getLong(KEY_SLEEP_FROM, 0L)
    fun setSleepFrom(elapsedMs: Long) = prefs.edit().putLong(KEY_SLEEP_FROM, elapsedMs).apply()
}

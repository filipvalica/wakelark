package app.wakelark.settings

import java.util.Locale

/**
 * The one line of current value under each category on the Settings list. Pure: the activity
 * reads the values and passes them in. A value shown here is a status ("Patience normal"),
 * not a description of the setting. To add a line for a new category, add a function here and
 * one row to [SettingsPage] (SettingsPage.kt).
 */
object SettingsSummaries {
    fun assistant(name: String, serverUrl: String, reminders: app.wakelark.timers.ReminderDelivery = app.wakelark.timers.ReminderDelivery.PHONE): String {
        val host = serverHost(serverUrl)
        val base = if (host.isBlank()) "$name, no server yet" else "$name, $host"
        return if (reminders == app.wakelark.timers.ReminderDelivery.SERVER) "$base, reminders by server" else base
    }

    /** "http://192.168.1.20:8091/" -> "192.168.1.20:8091". */
    fun serverHost(url: String): String =
        url.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')

    fun wake(phrase: String, onDevice: Boolean): String =
        "\"$phrase\", " + if (onDevice) "on-device listener" else "Google speech recognition"

    /** "Patience normal, interrupting auto"; patience is null for Custom. */
    fun listening(patience: Patience?, interrupt: InterruptMode): String =
        "Patience ${Patience.summary(patience).lowercase()}, " + InterruptMode.summary(interrupt)

    /** "Tone cues, speed 1.0x, phone voice". */
    fun speech(cues: CueMode, rate: Float, customVoice: Boolean): String =
        CueMode.summary(cues).replaceFirstChar { it.uppercase() } +
            String.format(Locale.US, ", speed %.1fx, %s", rate, if (customVoice) "chosen voice" else "phone voice")

    fun messages(readAloud: Boolean): String = if (readAloud) "Read aloud on" else "Read aloud off"

    /** What leaves the phone, in one line: "Messages off, location off, uploads off". */
    fun privacy(sharing: MessageSharing, shareLocation: Boolean, uploads: Boolean): String =
        privacyLine(sharing, if (shareLocation) "on" else "off", uploads)

    /** The same line with the four-way "Location for the assistant" in place of the old on/off. */
    fun privacy(sharing: MessageSharing, location: app.wakelark.location.LocationMode, uploads: Boolean): String =
        privacyLine(sharing, when (location) {
            app.wakelark.location.LocationMode.SEND -> "when needed"
            app.wakelark.location.LocationMode.ASK -> "asks first"
            app.wakelark.location.LocationMode.NONE -> "off"
            app.wakelark.location.LocationMode.FIXED -> "fixed place"
        }, uploads)

    private fun privacyLine(sharing: MessageSharing, location: String, uploads: Boolean): String =
        "Messages " + when (sharing) {
            MessageSharing.OFF -> "off"
            MessageSharing.ASK -> "when I ask"
            MessageSharing.ALWAYS -> "always"
        } + ", location $location, uploads " + (if (uploads) "on" else "off")

    /** What the assistant can read from the phone, by group; [ALERTS] is always shared, the rest follow their Privacy setting. */
    enum class Access { ACTIONS, ALARMS_TIMERS, SETTINGS, ALERTS, CONTACTS, MESSAGES }

    /** The groups shared right now, and the ones not, in display order. Messages count as shared in "when I ask" and "always". */
    fun privacyAccess(actions: Boolean, alarms: Boolean, settings: Boolean, contacts: Boolean, messages: MessageSharing): Pair<List<Access>, List<Access>> {
        val on = mapOf(Access.ACTIONS to actions, Access.ALARMS_TIMERS to alarms, Access.SETTINGS to settings, Access.ALERTS to true,
            Access.CONTACTS to contacts, Access.MESSAGES to (messages != MessageSharing.OFF))
        return on.keys.filter { on.getValue(it) } to on.keys.filter { !on.getValue(it) }
    }

    /** Confirmations: how notes are saved and whether a read-back text needs a yes. */
    fun confirmations(notesAtOnce: Boolean, textsWithoutYes: Boolean): String =
        "Notes " + (if (notesAtOnce) "save at once" else "ask first") + ", texts " + (if (textsWithoutYes) "send after a countdown" else "need a yes")

    /** "All 13 on" or "11 of 13 on", then the watch mode remarks. */
    fun phoneCommands(on: Int, total: Int, watch: String = "normal"): String =
        (if (on >= total) "All $total on" else "$on of $total on") + ", watch $watch"

    /** The voice button row on the Wake page. */
    fun voiceButton(isAssistant: Boolean, listening: Boolean): String = when {
        !isAssistant -> "Not the phone's assistant app yet. Tap to fix."
        !listening -> "Switched off under Advanced. Tap to test anyway."
        else -> "Ready. Tap to test the button."
    }

    fun appearance(theme: ThemeMode, accentHex: String): String = theme.label + ", " + accentName(accentHex)

    fun accentName(hex: String): String {
        val i = SettingsManager.ACCENT_COLOR_PRESETS.indexOfFirst { it.equals(hex, ignoreCase = true) }
        return ACCENT_NAMES.getOrElse(i) { ACCENT_NAMES[0] }.lowercase()
    }

    /** "Debug logging", then the recognizer in use when known: "Debug logging, Speech recognizer: Google". */
    fun diagnostics(levelLabel: String, recognizer: String? = null): String =
        "$levelLabel logging" + if (recognizer.isNullOrBlank()) "" else ", $recognizer"

    fun about(versionName: String): String = "Version $versionName"

    /** Same order as [SettingsManager.ACCENT_COLOR_PRESETS]. */
    val ACCENT_NAMES = listOf("Orange", "Blue", "Green", "Purple", "Red", "Teal")
}

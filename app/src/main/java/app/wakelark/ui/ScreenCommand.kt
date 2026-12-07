package app.wakelark.ui

import app.wakelark.settings.AssistantName
import app.wakelark.util.SpokenText

/**
 * "Take me to the chat", "show my alerts", "go to settings": opens one of the app's own screens (v65, request
 * 2026-11-17 17:00; on the drive "take me to the chat" opened the chat *settings* page). Alarms and timers are
 * [app.wakelark.alarms.AlarmsScreenCommand], camera mode is [app.wakelark.camera.CameraModeCommand]. Whole
 * utterance only, so "the chat was slow" goes to the assistant and "take me to the chat settings" stays a setting.
 */
object ScreenCommand {
    enum class Screen(val line: String, val activity: Class<*>) {
        CHAT("Opening the chat.", MainActivity::class.java),
        ALERTS("Opening alerts.", app.wakelark.alerts.AlertsActivity::class.java),
        SETTINGS("Opening settings.", app.wakelark.settings.SettingsActivity::class.java),
        SKILLS("Opening skills.", SkillsActivity::class.java),
    }

    const val LOCKED_LINE = "I can't open that screen while the phone is locked or another app is open. Open the app and ask again."

    /** From the background Android will not start a screen: [line] and the tap notification, or the locked line when no notification could be posted. */
    fun backgroundLine(line: String, notified: Boolean) = if (notified) "$line Tap the notification to open it." else LOCKED_LINE

    private const val VERB = "(?:take me (?:back )?to|go (?:back )?to|back to|show me|show|open|launch|bring up|pull up|switch to)"
    private const val TAIL = "(?: screen| page| list| view)?(?: please| now)?"
    // Lead-in politeness ("can you take me to the chat screen" opened the setting "Format text in the chat", drive 2026-11-18 15:40).
    private fun said(what: String) = Regex("^(?:(?:can|could|would|will) you )?(?:please )?$VERB(?: the| my)? (?:$what)$TAIL$")
    private val SAID = listOf(
        Screen.CHAT to said("chat|conversation|main screen|(?:wakelark|isaac)(?: app)?|app"),
        Screen.ALERTS to said("alerts?"),
        Screen.SETTINGS to said("settings|preferences"),
        Screen.SKILLS to said("skills?"),
    )

    /** "Open the permissions page": the system page for this app's permissions (setup/AppPermissions.openAppDetails). */
    private val PERMISSIONS = said("(?:app )?permissions|permission settings|app info")
    fun isPermissions(utterance: String) = PERMISSIONS.matches(SpokenText.norm(utterance, digits = false))
    const val PERMISSIONS_LINE = "Opening the permissions page."

    fun parse(utterance: String): Screen? {
        val s = SpokenText.norm(utterance, digits = false)
        if (said(Regex.escape(SpokenText.norm(AssistantName.current, digits = false)) + "(?: app)?").matches(s)) return Screen.CHAT
        return SAID.firstOrNull { it.second.matches(s) }?.first
    }
}

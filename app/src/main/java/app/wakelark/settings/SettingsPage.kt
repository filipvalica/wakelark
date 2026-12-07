package app.wakelark.settings

import app.wakelark.R

/**
 * The pages of Settings. The list on the first page is this enum, in order: a page appears
 * there by being added here. To add a setting to a page: a key in SettingsManager, one row in
 * that page's layout (res/layout/settings_page_*.xml: SwitchRow, SliderRow or a text field),
 * and one line in SettingsActivity's `switchBindings` for a switch, or a `bind...` call for
 * anything else. Mention it in [SettingsSummaries] only if the list line should change.
 *
 * [title] is both the list label and the page title; Android's guidance is that they match.
 */
enum class SettingsPage(val title: Int, val icon: Int, val layoutId: Int, val group: Int, val parent: SettingsPage? = null) {
    PERMISSIONS(R.string.settings_page_permissions, R.drawable.ic_set_lock, R.id.page_permissions, 0),
    ASSISTANT(R.string.settings_page_assistant, R.drawable.ic_set_cloud, R.id.page_assistant, 1),
    WAKE(R.string.settings_page_wake, R.drawable.ic_set_hearing, R.id.page_wake, 1),
    LISTENING(R.string.settings_page_listening, R.drawable.ic_set_tune, R.id.page_listening, 1),
    SPEECH(R.string.settings_page_speech, R.drawable.ic_set_volume_up, R.id.page_speech, 1),
    MESSAGES(R.string.settings_page_messages, R.drawable.ic_set_chat, R.id.page_messages, 1),
    /** Opens its own screen (PhoneCommandsActivity) rather than a page here. It also holds the camera options. */
    PHONE_COMMANDS(R.string.settings_page_phone_commands, R.drawable.ic_set_phone_android, 0, 1),
    PRIVACY(R.string.settings_page_privacy, R.drawable.ic_set_shield, R.id.page_privacy, 2),
    CONFIRMATIONS(R.string.settings_page_confirmations, R.drawable.ic_set_check_circle, R.id.page_confirmations, 2),
    APPEARANCE(R.string.settings_page_appearance, R.drawable.ic_set_palette, R.id.page_appearance, 2),
    DIAGNOSTICS(R.string.settings_page_diagnostics, R.drawable.ic_set_bug_report, R.id.page_diagnostics, 2),
    ABOUT(R.string.settings_page_about, R.drawable.ic_set_info, R.id.page_about, 2),
    /** A page inside Sounds & voice, not on the list ([group] -1); back goes to its [parent]. */
    CUE_SOUNDS(R.string.settings_page_cue_sounds, R.drawable.ic_set_volume_up, R.id.page_cue_sounds, -1, SPEECH);

    /** Whether the page has a line on the Settings list. */
    val onList: Boolean get() = group >= 0

    companion object {
        fun fromName(name: String?): SettingsPage? = entries.firstOrNull { it.name == name }
    }
}

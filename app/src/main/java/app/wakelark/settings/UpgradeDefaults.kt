package app.wakelark.settings

/**
 * Handles the change of two defaults on installs created before they changed. A fresh install
 * gets the current ones: the theme follows the phone and the log is Normal. An older install
 * keeps what it had (dark, Verbose), by storing the old effective value once, the first time the
 * settings are read. Pure, so the rule is tested; [SettingsManager] applies the plan.
 */
object UpgradeDefaults {
    /** Written once the check has run, so it never runs twice. */
    const val KEY_CHECKED = "v46_upgrade_checked"
    /** True when the check found an earlier install; setup reads it to leave its choices alone. */
    const val KEY_UPGRADED = "v46_upgraded"

    /** Keys an earlier version wrote on first use: any of them means this is not a fresh install. */
    private val EARLIER_KEYS = setOf("server_url", "beelink_ip", "gateway_token", "first_run", "voice_mode_enabled", "wake_phrase", "assistant_name")

    /** What to store: [darkTheme] true means write the old dark default, [verboseLog] the old Verbose log level. */
    data class Plan(val upgraded: Boolean, val darkTheme: Boolean, val verboseLog: Boolean)

    fun plan(keys: Set<String>): Plan {
        val upgraded = keys.any { it in EARLIER_KEYS }
        return Plan(
            upgraded = upgraded,
            darkTheme = upgraded && "key_dark_mode" !in keys && "theme_mode" !in keys,
            verboseLog = upgraded && "log_level" !in keys,
        )
    }
}

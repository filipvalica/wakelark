package app.wakelark.ui

import app.wakelark.R

/**
 * The theme overlay for the user's accent color, so Material buttons, sliders and switches
 * use it instead of the default orange. [install] lays it over every activity's theme (2026-11-23,
 * row 11:30: only Settings and the guided setup had it, so the chat, drawer, camera, Tasks and
 * Phone commands stayed orange).
 */
object AccentTheme {
    fun install(application: android.app.Application) = application.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
        // Runs inside super.onCreate, before the activity's setContentView inflates anything.
        override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) {
            val hex = try { app.wakelark.settings.SettingsManager.getInstance(activity).getUserAccentColor() } catch (_: Exception) { "" }
            activity.theme.applyStyle(styleFor(hex), true)
        }
        override fun onActivityStarted(activity: android.app.Activity) {}
        override fun onActivityResumed(activity: android.app.Activity) {}
        override fun onActivityPaused(activity: android.app.Activity) {}
        override fun onActivityStopped(activity: android.app.Activity) {}
        override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) {}
        override fun onActivityDestroyed(activity: android.app.Activity) {}
    })

    fun styleFor(hex: String): Int = when (hex.lowercase()) {
        "#1565c0" -> R.style.Theme_Wakelark_Overlay_Blue
        "#2e7d32" -> R.style.Theme_Wakelark_Overlay_Green
        "#7b1fa2" -> R.style.Theme_Wakelark_Overlay_Purple
        "#c62828" -> R.style.Theme_Wakelark_Overlay_Red
        "#00838f" -> R.style.Theme_Wakelark_Overlay_Teal
        else -> R.style.Theme_Wakelark_Overlay_Orange  // default / unknown
    }
}

package app.wakelark.screenshot

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import app.wakelark.util.AppLogger

/**
 * Puts screen access back after an app update switched it off. Android may drop an accessibility service on
 * reinstall, and the screenshot step then answered "I need screen access first" (2026-11-06 v57 rig run).
 * Works only when the user granted WRITE_SECURE_SETTINGS once over adb
 * (adb shell pm grant app.wakelark android.permission.WRITE_SECURE_SETTINGS); that grant survives updates.
 * It only restores access the user had turned on before: it never turns it on for the first time.
 */
object ScreenAccessRestore {
    private const val TAG = "ScreenAccess"
    private const val PREFS = "screen_access"
    private const val KEY_WAS_ON = "was_on"

    fun check(context: Context) {
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (ScreenshotService.isEnabled(context)) { prefs.edit().putBoolean(KEY_WAS_ON, true).apply(); return }
            if (!prefs.getBoolean(KEY_WAS_ON, false)) return
            if (context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) {
                AppLogger.w(TAG, "screen access is off after being on; cannot restore it (no WRITE_SECURE_SETTINGS grant)")
                return
            }
            val cr = context.contentResolver
            val component = "${context.packageName}/${ScreenshotService::class.java.name}"
            val now = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, ScreenAccess.withService(now, component))
            Settings.Secure.putString(cr, Settings.Secure.ACCESSIBILITY_ENABLED, "1")
            AppLogger.i(TAG, "screen access was off after an update: restored")
        } catch (e: Exception) {
            AppLogger.w(TAG, "screen access restore failed: ${e.javaClass.simpleName}")
        }
    }
}

package app.wakelark.navigation

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import app.wakelark.screenshot.ScreenshotService

/**
 * Starts another app's screen. With the app in the background the start goes through Wakelark's accessibility
 * service when it is bound: Android exempts the app that has a bound accessibility service from the background
 * start limit (v51 17:19 and 17:26 got a tap notification instead of the Clock app and Claude).
 */
object ActivityStarter {
    fun start(context: Context, intent: Intent) {
        val via = if (!foreground()) ScreenshotService.serviceContext() else null
        (via ?: context).startActivity(intent)
    }

    /** Is Wakelark on screen right now (the app-wide answer, used by every launcher). */
    fun foreground(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    /** True when Android lets this app open a screen right now (see [MapsPolicy] for the Android 15 rule). */
    fun canOpenNow(context: Context): Boolean =
        MapsPolicy.canOpen(Build.VERSION.SDK_INT, Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && Settings.canDrawOverlays(context), foreground(),
            ScreenshotService.isConnected())
}

package app.wakelark.setup

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import app.wakelark.util.AppLogger

/**
 * The permission groups and system-settings doors that MainActivity, Settings and the guided
 * setup all use. They were three copies of the same lists; one changed without
 * the others would ask for a different set depending on where the user tapped.
 */
object AppPermissions {
    /**
     * "Call Sam", contact lookups, and answering a ringing call (calls/Dialer.answer). The third
     * was "android.permission.ANSWER_PHONE_COMMANDS" until 2026-10-29, which Android does not
     * have: it never showed as granted (the phone log listed it false while Phone was allowed),
     * and setup's Calls step could never finish. ANSWER_PHONE_CALLS is the real one.
     */
    val CALLS = listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS)
    /** New texts ("text Sam saying ..."); replies go through the notification's Reply button instead. */
    val TEXTS = listOf(Manifest.permission.SEND_SMS)
    /** Settings' one "Calls, contacts and new texts" button. */
    val PHONE = CALLS + TEXTS
    val CAMERA = listOf(Manifest.permission.CAMERA)
    /** "What's on my calendar": read-only, asked the first time (JustInTime). */
    val CALENDAR = listOf(Manifest.permission.READ_CALENDAR)
    private val LOCATION_ALL = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

    /** Keys of MainActivity's ask-once flags (prefs "permissions"); setup sets them so the main screen does not ask again. */
    const val ASKED_CAMERA = "camera_asked"
    /**
     * Bumped to v41: installs that had already spent "v32" never asked for
     * ANSWER_PHONE_CALLS, the permission this version fixed. CALL_PHONE is in the same group
     * and already granted for them, so the ask shows no dialog and just grants it.
     */
    const val ASKED_PHONE = "phone_asked_v41"

    fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun missing(context: Context, permissions: List<String>): List<String> = permissions.filter { !granted(context, it) }

    fun allGranted(context: Context, permissions: List<String>) = missing(context, permissions).isEmpty()

    /** POST_NOTIFICATIONS is a runtime permission from Android 13; before that notifications are on by default. */
    fun notificationPermission(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()

    /**
     * The location permissions the manifest asks for, read at run time: a feature that needs
     * location ("remember where I parked") declares them, and the setup step appears with it.
     */
    fun location(context: Context): List<String> = try {
        val declared = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().toSet()
        withCoarse(LOCATION_ALL.filter { it in declared })
    } catch (e: Exception) {
        AppLogger.w("AppPermissions", "could not read the manifest's permissions: ${e.message}")
        emptyList()
    }

    /**
     * Android 12+ ignores a request for fine location alone from an app targeting 31+, so the
     * step could never complete; coarse always goes with fine.
     */
    fun withCoarse(declared: List<String>): List<String> =
        if (Manifest.permission.ACCESS_FINE_LOCATION in declared && Manifest.permission.ACCESS_COARSE_LOCATION !in declared)
            declared + Manifest.permission.ACCESS_COARSE_LOCATION
        else declared

    /** What to ask for: the declared location permissions, or fine and coarse when the manifest could not be read. */
    fun locationToAsk(context: Context): List<String> =
        location(context).ifEmpty { listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION) }

    /** Coarse alone is enough to count as allowed: Android 12+ lets the user grant only approximate location. */
    fun locationGranted(context: Context): Boolean = location(context).any { granted(context, it) }

    /**
     * After a refusal Android stops showing the dialog and answers "denied" at once. When none
     * of [asked] came back granted and none may be asked again, the app's own settings page is
     * the only way left.
     */
    fun permanentlyRefused(activity: Activity, asked: Collection<String>, deniedLaunches: Int): Boolean =
        asked.isNotEmpty() && asked.none { granted(activity, it) || activity.shouldShowRequestPermissionRationale(it) } &&
            refusedFor(deniedLaunches)

    /**
     * Dismissing the first dialog (back, or a tap outside) leaves "granted" and "may ask
     * again" both false, the same as a real "don't ask again", so one denial proves nothing:
     * the settings page is offered only after the second.
     */
    fun refusedFor(deniedLaunches: Int): Boolean = deniedLaunches >= 2

    /**
     * What the Permissions & access page shows, as stable keys: the same checks, for the state the app posts to the server
     * (the assistant said "I need screen access first" while the page read All allowed, 2026-11-05). [screen_service] is
     * the screenshot service actually bound, which is what a screenshot needs; [screen_reading] is only the switch.
     */
    fun grants(context: Context): Map<String, Boolean> = mapOf(
        "microphone" to allGranted(context, listOf(Manifest.permission.RECORD_AUDIO)),
        "notifications" to androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled(),
        "calls_contacts_texts" to allGranted(context, PHONE),
        "read_reply_messages" to app.wakelark.texts.MessageListener.hasAccess(context),
        "location" to app.wakelark.parking.ParkingManager.hasPermission(context),
        "camera" to allGranted(context, CAMERA),
        "screen_reading" to app.wakelark.screenshot.ScreenshotService.isEnabled(context),
        "screen_service" to app.wakelark.screenshot.ScreenshotService.isConnected(),
        "background_use" to batteryExempt(context),
    )

    /** Notification policy access: lets the alerts channel come through Do Not Disturb, as a text does. */
    fun dndAccess(context: Context): Boolean =
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).isNotificationPolicyAccessGranted

    fun openDndAccess(context: Context) {
        try { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) } catch (_: Exception) { openAppDetails(context) }
    }

    fun openAppDetails(context: Context) {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
    }

    /** Digital assistant app setting: Android does not let an app make itself the assistant. */
    fun openAssistantSettings(context: Context) {
        for (action in listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) {
            try { context.startActivity(Intent(action)); return } catch (_: Exception) { }
        }
        openAppDetails(context)
    }

    /** The wake listener is a foreground service; battery optimisation can still stop it on some phones. */
    fun batteryExempt(context: Context): Boolean =
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(context.packageName)

    /** The system's own "allow to run in the background?" dialog; the full list where a phone has removed it. */
    @android.annotation.SuppressLint("BatteryLife")
    fun requestBatteryExemption(context: Context) {
        try {
            context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
        } catch (_: Exception) {
            try { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) { openAppDetails(context) }
        }
    }
}

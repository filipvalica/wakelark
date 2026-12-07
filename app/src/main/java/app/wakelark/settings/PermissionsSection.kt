package app.wakelark.settings

import android.content.Intent
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import app.wakelark.R
import app.wakelark.parking.ParkingManager
import app.wakelark.setup.AppPermissions
import app.wakelark.texts.MessageListener
import app.wakelark.util.AppLogger
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors

/**
 * Settings, "Permissions & access": one row per thing the app may be allowed to do, each with
 * its icon, name, a line saying why, and its state (icon plus word, never colour alone). A row
 * that needs a grant has an Allow button; a tap on the row does the same. Allowed rows open
 * the system page where the permission can be reviewed. The words are in [PermissionRowText]
 * (tested); the lists of permissions are [AppPermissions]'s, shared with Main and the setup.
 *
 * Android stops showing its dialog after a refusal. The first dismissal proves nothing (it
 * looks like "don't ask again"), so a row becomes "blocked", and its button "Open settings",
 * only after two refusals ([AppPermissions.permanentlyRefused]).
 */
class PermissionsSection(
    private val activity: AppCompatActivity,
    /** Called when the count may have changed, so the Settings list can refresh its line. */
    private val onChanged: () -> Unit,
    /** Called after location was asked: the service adds its location type on its next start intent. */
    private val onLocationAsked: () -> Unit,
) {
    private class Item(
        val key: String,
        val name: Int,
        val why: Int,
        val icon: Int,
        val allowed: () -> Boolean,
        /** The runtime permissions behind this row, or empty when it is a system page only. */
        val permissions: () -> List<String>,
        /** Where an Allow tap goes when no dialog can help. */
        val openSettings: () -> Unit,
        /** The row is a system page by nature (no dialog): an Allow tap goes to [openSettings]. */
        val opensSystemPage: Boolean = false,
        /** Called instead of the dialog when it is neither a dialog nor [openSettings]. */
        val customAsk: (() -> Unit)? = null,
        /** Not counted in "N of M allowed": needed only for one optional feature. */
        val optional: Boolean = false,
    ) {
        lateinit var row: View
    }

    private val blocked = mutableSetOf<String>()
    private val denials = mutableMapOf<String, Int>()
    private var asking: Item? = null
    private var asked: List<String> = emptyList()

    private val launcher = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        AppLogger.i(TAG, "${asking?.key}: " + result.entries.joinToString { "${it.key.substringAfterLast('.')}=${it.value}" })
        val item = asking
        if (item != null) {
            if (item.allowed()) { denials.remove(item.key); blocked.remove(item.key) }
            else {
                denials[item.key] = (denials[item.key] ?: 0) + 1
                if (AppPermissions.permanentlyRefused(activity, asked, denials[item.key] ?: 0)) blocked.add(item.key)
            }
            if (item.key == KEY_LOCATION) onLocationAsked()
        }
        asking = null
        refresh()
    }

    private val items: List<Item> = listOf(
        Item("mic", R.string.perm_mic_name, R.string.perm_mic_why, R.drawable.ic_set_mic,
            { AppPermissions.allGranted(activity, MIC) }, { MIC }, ::openAppDetails),
        Item("notifications", R.string.perm_notifications_name, R.string.perm_notifications_why, R.drawable.ic_set_notifications,
            { NotificationManagerCompat.from(activity).areNotificationsEnabled() },
            { AppPermissions.notificationPermission() }, ::openNotificationSettings),
        Item("calls", R.string.perm_calls_name, R.string.perm_calls_why, R.drawable.ic_set_call,
            { AppPermissions.allGranted(activity, AppPermissions.PHONE) }, { AppPermissions.PHONE }, ::openAppDetails),
        Item("messages", R.string.perm_messages_name, R.string.perm_messages_why, R.drawable.ic_set_chat,
            { MessageListener.hasAccess(activity) }, { emptyList() },
            { activity.startActivity(MessageListener.accessSettingsIntent()) },
            opensSystemPage = true),
        Item(KEY_LOCATION, R.string.perm_location_name, R.string.perm_location_why, R.drawable.ic_set_location,
            { ParkingManager.hasPermission(activity) },
            { AppPermissions.locationToAsk(activity) },
            ::openAppDetails),
        Item("camera", R.string.perm_camera_name, R.string.perm_camera_why, R.drawable.ic_set_camera,
            { AppPermissions.allGranted(activity, AppPermissions.CAMERA) }, { AppPermissions.CAMERA }, ::openAppDetails),
        Item("screen", R.string.perm_screen_name, R.string.perm_screen_why, R.drawable.ic_set_phone_android,
            { app.wakelark.screenshot.ScreenshotService.isEnabled(activity) }, { emptyList() },
            { activity.startActivity(app.wakelark.screenshot.ScreenshotService.settingsIntent()) },
            opensSystemPage = true, optional = true),
        // Grants the rig gave over adb until v0.73; an update can drop one, so each shows here (2026-11-21).
        Item("full_screen", R.string.perm_full_screen_name, R.string.perm_full_screen_why, R.drawable.ic_set_notifications,
            { app.wakelark.timers.TimerManager.canShowRingScreen(activity) }, { emptyList() },
            { openSystemPage(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT) }, opensSystemPage = true),
        Item("alarms", R.string.perm_alarms_name, R.string.perm_alarms_why, R.drawable.ic_set_info,
            { app.wakelark.timers.TimerManager.canRingOnTime(activity) }, { emptyList() },
            { openSystemPage(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM) }, opensSystemPage = true),
        Item("calendar", R.string.perm_calendar_name, R.string.perm_calendar_why, R.drawable.ic_set_info,
            { AppPermissions.allGranted(activity, AppPermissions.CALENDAR) }, { AppPermissions.CALENDAR }, ::openAppDetails),
        Item("dnd", R.string.perm_dnd_name, R.string.perm_dnd_why, R.drawable.ic_set_volume_up,
            { AppPermissions.dndAccess(activity) }, { emptyList() },
            { AppPermissions.openDndAccess(activity) }, opensSystemPage = true, optional = true),
        Item("background", R.string.perm_background_name, R.string.perm_background_why, R.drawable.ic_set_battery,
            { AppPermissions.batteryExempt(activity) }, { emptyList() },
            { openBatterySettings() },
            customAsk = { AppPermissions.requestBatteryExemption(activity) }),
    )

    private lateinit var summaryText: TextView
    private lateinit var summaryIcon: ImageView

    /** Fills [list] with the rows; [summaryIcon] and [summaryText] are the status line above them. */
    fun build(list: LinearLayout, summaryIcon: ImageView, summaryText: TextView) {
        this.summaryIcon = summaryIcon
        this.summaryText = summaryText
        val inflater = LayoutInflater.from(activity)
        for (item in items) {
            val row = inflater.inflate(R.layout.view_permission_row, list, false)
            row.findViewById<ImageView>(R.id.perm_icon).setImageResource(item.icon)
            row.findViewById<TextView>(R.id.perm_title).setText(item.name)
            row.findViewById<TextView>(R.id.perm_why).setText(item.why)
            row.setOnClickListener { act(item) }
            row.findViewById<MaterialButton>(R.id.perm_button).apply {
                setOnClickListener { act(item) }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            item.row = row
            list.addView(row)
        }
        refresh()
    }

    /** Allowed and total, for the Settings list. */
    fun counts(): Pair<Int, Int> = PermissionRowText.counts(items.map { it.allowed() to it.optional })

    fun summary(): String = counts().let { (a, t) -> PermissionRowText.summary(a, t) }

    /** Redraws every row from the current grants. Called on resume and after a result. */
    fun refresh() {
        if (!::summaryText.isInitialized) return
        val warn = ContextCompat.getColor(activity, R.color.settings_warning_text)
        val primary = resolveColor(android.R.attr.textColorPrimary)
        val accent = resolveColor(androidx.appcompat.R.attr.colorPrimary)
        for (item in items) {
            val allowed = item.allowed()
            val isBlocked = !allowed && item.key in blocked
            val row = item.row
            val state = row.findViewById<TextView>(R.id.perm_state)
            val stateIcon = row.findViewById<ImageView>(R.id.perm_state_icon)
            state.text = PermissionRowText.state(allowed)
            state.setTextColor(if (allowed) primary else warn)
            stateIcon.setImageResource(if (allowed) R.drawable.ic_set_check_circle else R.drawable.ic_set_warning)
            ImageViewCompat.setImageTintList(stateIcon, android.content.res.ColorStateList.valueOf(if (allowed) accent else warn))
            val label = PermissionRowText.buttonLabel(allowed, isBlocked)
            row.findViewById<MaterialButton>(R.id.perm_button).apply {
                visibility = if (label == null) View.GONE else View.VISIBLE
                text = label
            }
            row.contentDescription = PermissionRowText.description(
                activity.getString(item.name), activity.getString(item.why), allowed, isBlocked)
        }
        val (allowed, total) = counts()
        summaryText.text = PermissionRowText.summary(allowed, total)
        val all = allowed >= total
        summaryText.setTextColor(if (all) primary else warn)
        summaryIcon.setImageResource(if (all) R.drawable.ic_set_check_circle else R.drawable.ic_set_warning)
        ImageViewCompat.setImageTintList(summaryIcon, android.content.res.ColorStateList.valueOf(if (all) accent else warn))
        onChanged()
    }

    private fun act(item: Item) {
        if (item.allowed() || item.opensSystemPage) { item.openSettings(); return }
        if (item.customAsk != null) { item.customAsk.invoke(); return }
        val perms = AppPermissions.missing(activity, item.permissions())
        // Notifications: the permission may be granted while the channel is off; then only the system page helps.
        if (perms.isEmpty() || item.key in blocked) { item.openSettings(); return }
        asking = item
        asked = perms
        launcher.launch(perms.toTypedArray())
    }

    /** Asks for location when it is not allowed yet (the "Share my location" switch just went on). */
    fun askLocation() {
        items.firstOrNull { it.key == KEY_LOCATION }?.takeIf { !it.allowed() }?.let { act(it) }
    }

    private fun openAppDetails() = AppPermissions.openAppDetails(activity)

    private fun openNotificationSettings() {
        try {
            activity.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))
        } catch (_: Exception) { openAppDetails() }
    }

    /** A per-app system page ([action] with this package), else the app's details page. */
    private fun openSystemPage(action: String) {
        try { activity.startActivity(Intent(action, android.net.Uri.fromParts("package", activity.packageName, null))) } catch (_: Exception) { openAppDetails() }
    }

    private fun openBatterySettings() {
        try { activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) { openAppDetails() }
    }

    private fun resolveColor(attr: Int): Int = MaterialColors.getColor(activity, attr, 0)

    companion object {
        private const val TAG = "PermissionsSection"
        private const val KEY_LOCATION = "location"
        private val MIC = listOf(android.Manifest.permission.RECORD_AUDIO)
    }
}

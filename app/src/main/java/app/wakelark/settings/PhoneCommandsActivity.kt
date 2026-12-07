package app.wakelark.settings

import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import app.wakelark.R
import app.wakelark.commands.PhoneCommand
import app.wakelark.play.AppLauncher
import app.wakelark.play.MusicAppChoices
import app.wakelark.play.OpenAppsChoices
import app.wakelark.play.PlayLauncher
import app.wakelark.setup.AppPermissions
import app.wakelark.util.AppLogger

/**
 * Settings, Phone commands & camera. The commands the phone handles itself, in families
 * ([PhoneCommandFamily]): one switch per family, the individual commands one tap deeper, and
 * under a family the permission it needs with its state ("Camera not allowed. Tap to allow.").
 * The whole row of a switch is the touch target. Below them the camera options (watch style,
 * and, folded under Advanced, the watch interval, Boxes follow and the shutter signals) and the alarm options (snooze length, how long
 * an alarm rings). Built from the registry, not a layout file,
 * so a new command shows up by being added there. A switch saves at once: VoiceService reads
 * the switches on every utterance.
 */
class PhoneCommandsActivity : AppCompatActivity() {
    private lateinit var settings: SettingsManager
    private val familyViews = mutableMapOf<PhoneCommandFamily, FamilyViews>()
    private val denials = mutableMapOf<PhoneCommandFamily, Int>()
    private var asking: PhoneCommandFamily? = null

    private class FamilyViews(val parent: MaterialSwitch, val count: TextView, val permission: TextView, val members: Map<PhoneCommand, MaterialSwitch>,
                              val head: View, val rows: Map<PhoneCommand, View>)

    /** Updates the Alarm sound row after the system sound picker returns. */
    private var alarmSoundShown: (() -> Unit)? = null
    private val alarmSoundPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val uri = result.data?.let { androidx.core.content.IntentCompat.getParcelableExtra(it, android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI, android.net.Uri::class.java) }
        settings.setAlarmSound(when (uri) {
            null -> ""  // Silent
            android.provider.Settings.System.DEFAULT_ALARM_ALERT_URI -> null
            else -> uri.toString()
        })
        AppLogger.i("AlarmSound", "set to ${settings.getAlarmSound()?.ifEmpty { "Silent" } ?: "the phone's default"}")
        alarmSoundShown?.invoke()
    }

    private fun alarmSoundName(): String = when (val s = settings.getAlarmSound()) {
        null -> getString(R.string.alarm_sound_default)
        "" -> getString(R.string.alarm_sound_silent)
        else -> try { android.media.RingtoneManager.getRingtone(this, android.net.Uri.parse(s))?.getTitle(this) } catch (_: Exception) { null }
            ?: getString(R.string.alarm_sound_chosen)
    }

    private fun pickAlarmSound() {
        val current = when (val s = settings.getAlarmSound()) {
            null -> android.provider.Settings.System.DEFAULT_ALARM_ALERT_URI
            "" -> null
            else -> android.net.Uri.parse(s)
        }
        alarmSoundPicker.launch(android.content.Intent(android.media.RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TYPE, android.media.RingtoneManager.TYPE_ALARM)
            putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TITLE, getString(R.string.alarm_sound_title))
            putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
            putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, android.provider.Settings.System.DEFAULT_ALARM_ALERT_URI)
            putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, current)
        })
    }

    private val launcher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val family = asking
        asking = null
        refresh()
        if (family != null && !permissionAllowed(family.permission)) {
            denials[family] = (denials[family] ?: 0) + 1
            // Android stops showing its dialog after refusals; the app's own settings page is the way then.
            if ((denials[family] ?: 0) >= 2) AppPermissions.openAppDetails(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = SettingsManager.getInstance(this)
        supportActionBar?.apply {
            title = getString(R.string.settings_page_phone_commands)
            setDisplayHomeAsUpEnabled(true)
        }
        val pad = dp(16)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        list.addView(text(getString(R.string.phone_commands_intro_v46), 14f, secondary = true).apply { setPadding(0, 0, 0, dp(12)) })
        for (f in PhoneCommandFamily.entries) list.addView(familyCard(f))
        list.addView(heading(getString(R.string.settings_head_commands_always)))
        list.addView(text(getString(R.string.phone_commands_always_note), 14f, secondary = true).apply { setPadding(0, 0, 0, dp(8)) })
        for (c in PhoneCommand.entries.filter { !it.switchable }) list.addView(fixedCard(c))
        list.addView(heading(getString(R.string.settings_head_camera)))
        list.addView(cameraSection())
        list.addView(alarmSection())
        setContentView(ScrollView(this).apply { addView(list) })
        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (familyViews.isNotEmpty()) refresh()
    }

    private fun permissionAllowed(p: PhoneCommandFamily.Permission): Boolean = when (p) {
        PhoneCommandFamily.Permission.NONE -> true
        PhoneCommandFamily.Permission.CAMERA -> AppPermissions.allGranted(this, AppPermissions.CAMERA)
        PhoneCommandFamily.Permission.PHONE -> AppPermissions.allGranted(this, AppPermissions.PHONE)
        PhoneCommandFamily.Permission.LOCATION -> AppPermissions.locationGranted(this)
    }

    private fun permissionList(p: PhoneCommandFamily.Permission): List<String> = when (p) {
        PhoneCommandFamily.Permission.NONE -> emptyList()
        PhoneCommandFamily.Permission.CAMERA -> AppPermissions.CAMERA
        PhoneCommandFamily.Permission.PHONE -> AppPermissions.PHONE
        PhoneCommandFamily.Permission.LOCATION -> AppPermissions.locationToAsk(this)
    }

    /** One card per family: the family switch, its count, its permission state, and the commands behind a tap. */
    private fun familyCard(f: PhoneCommandFamily): MaterialCardView {
        val off = settings.getCommandsOff()
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val parent = MaterialSwitch(this).apply { isClickable = false; isFocusable = false; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            isClickable = true
            isFocusable = true
            setBackgroundResource(selectableBackground())
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(text(f.title, 16f, bold = true))
        val count = text("", 14f, secondary = true)
        titles.addView(count)
        head.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(parent)
        body.addView(head)

        val permission = text("", 14f, secondary = true).apply {
            setPadding(dp(16), 0, dp(16), dp(10))
            minimumHeight = dp(48)
            gravity = android.view.Gravity.CENTER_VERTICAL
            setTextColor(androidx.core.content.ContextCompat.getColor(this@PhoneCommandsActivity, R.color.settings_warning_text))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                asking = f
                val missing = AppPermissions.missing(this@PhoneCommandsActivity, permissionList(f.permission))
                if ((denials[f] ?: 0) >= 2 || missing.isEmpty()) AppPermissions.openAppDetails(this@PhoneCommandsActivity)
                else launcher.launch(missing.toTypedArray())
            }
        }
        body.addView(permission)

        val members = LinkedHashMap<PhoneCommand, MaterialSwitch>()
        val rows = HashMap<PhoneCommand, View>()
        val memberList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        for (c in f.members) {
            val sw = MaterialSwitch(this).apply { isClickable = false; isFocusable = false; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; isChecked = c !in off }
            members[c] = sw
            memberList.addView(memberRow(c, sw).also { rows[c] = it })
        }
        if (f == PhoneCommandFamily.MUSIC) { memberList.addView(musicAppRow()); memberList.addView(openAppsRow()) }
        val toggle = text(getString(R.string.phone_commands_show), 14f, bold = true).apply {
            setPadding(dp(16), dp(2), dp(16), dp(12))
            minimumHeight = dp(48)
            gravity = android.view.Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setBackgroundResource(selectableBackground())
            setOnClickListener {
                val open = memberList.visibility != View.VISIBLE
                memberList.visibility = if (open) View.VISIBLE else View.GONE
                text = getString(if (open) R.string.phone_commands_hide else R.string.phone_commands_show)
            }
        }
        body.addView(toggle)
        body.addView(memberList)

        head.setOnClickListener {
            settings.setCommandsOff(f.toggled(settings.getCommandsOff()))
            AppLogger.i("PhoneCommands", "${f.name} family -> ${f.state(settings.getCommandsOff())}")
            refresh()
        }
        familyViews[f] = FamilyViews(parent, count, permission, members, head, rows)
        return card(body)
    }

    /** A command inside a family: title, what it does, examples; the whole row toggles its switch. */
    private fun memberRow(c: PhoneCommand, sw: MaterialSwitch): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            isClickable = true
            isFocusable = true
            setBackgroundResource(selectableBackground())
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; minimumHeight = dp(48) }
        head.addView(text(c.title, 16f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(sw)
        row.addView(head)
        row.addView(text(c.description, 14f, secondary = true).apply { setPadding(0, dp(2), 0, dp(4)) })
        row.addView(text(c.examples.joinToString("\n") { "• \"$it\"" }, 14f, secondary = true))
        row.setOnClickListener {
            val on = !sw.isChecked
            settings.setCommandOn(c, on)
            AppLogger.i("PhoneCommands", "${c.id} ${if (on) "on" else "off"}")
            refresh()
        }
        androidx.core.view.ViewCompat.setStateDescription(row, null)
        row.contentDescription = c.title
        return row
    }

    private fun fixedCard(c: PhoneCommand): MaterialCardView {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14)) }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(text(c.title, 16f, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(text(getString(R.string.phone_commands_always_on), 13f, secondary = true))
        body.addView(head)
        body.addView(text(c.description, 14f, secondary = true).apply { setPadding(0, dp(4), 0, dp(4)) })
        body.addView(text(c.examples.joinToString("\n") { "• \"$it\"" }, 14f, secondary = true).apply { setTextIsSelectable(true) })
        return card(body)
    }

    /** Snooze length and how long an unanswered alarm rings (v61; both were fixed at 10 minutes), the alarm sound and vibration (row 2026-11-23 14:50). */
    private fun alarmSection(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(getString(R.string.alarms_section_title), 16f, bold = true))
        fun minutes(title: Int, summary: Int, get: () -> Int, set: (Int) -> Unit) = SliderRow(this).apply {
            setTitle(getString(title))
            setSummary(getString(summary))
            fun text(m: Int) = getString(R.string.label_minutes_value, m)
            useStops(DurationStops.ALARM_MIN) { text(it.toInt()) }
            value = get().toFloat()
            setValueText(text(value.toInt()))
            onChange { v, fromUser -> setValueText(text(v.toInt())); if (fromUser) set(v.toInt()) }
        }
        col.addView(minutes(R.string.slider_title_snooze, R.string.slider_summary_snooze, settings::getSnoozeMinutes, settings::setSnoozeMinutes))
        col.addView(minutes(R.string.slider_title_alarm_ring, R.string.slider_summary_alarm_ring, settings::getAlarmRingMinutes, settings::setAlarmRingMinutes))
        col.addView(valueRow(R.string.alarm_sound_title, R.string.alarm_sound_summary, ::alarmSoundName) { refresh -> alarmSoundShown = refresh; pickAlarmSound() }
            .apply { setPadding(0, dp(12), 0, dp(12)) })
        col.addView(SwitchRow(this).apply {
            setTitle(getString(R.string.alarm_vibrate_title))
            setSummary(getString(R.string.alarm_vibrate_summary))
            isChecked = settings.isAlarmVibrate()
            onChange { settings.setAlarmVibrate(it) }
        })
        return card(col.also { it.setPadding(dp(16), dp(14), dp(16), dp(6)) })
    }

    /** Watch mode remarks (only when asked / only for something important / when something changes) and, folded under Advanced, how often watch mode looks. */
    private fun cameraSection(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(getString(R.string.watch_style_title), 16f, bold = true))
        val group = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val options = listOf(
            Triple(app.wakelark.camera.WatchRemarks.ASK, R.string.watch_remarks_ask, R.string.watch_remarks_ask_summary),
            Triple(app.wakelark.camera.WatchRemarks.IMPORTANT, R.string.watch_remarks_important, R.string.watch_remarks_important_summary),
            Triple(app.wakelark.camera.WatchRemarks.CHANGES, R.string.watch_remarks_changes, R.string.watch_remarks_changes_summary),
        )
        val ids = options.associate { (r, label, summary) ->
            val radio = RadioButton(this).apply { id = View.generateViewId(); text = getString(label) }
            group.addView(radio)
            group.addView(text(getString(summary), 12f, secondary = true).apply { setPadding(dp(32), 0, 0, 0) })
            radio.id to r
        }
        group.check(ids.entries.first { it.value == settings.getWatchRemarks() }.key)
        group.setOnCheckedChangeListener { _, id -> ids[id]?.let(settings::setWatchRemarks) }
        col.addView(group)

        val interval = SliderRow(this).apply {
            setTitle(getString(R.string.slider_title_watch_interval))
            setSummary(getString(R.string.slider_summary_watch_interval))
            fun text(sec: Int) = getString(R.string.label_watch_interval_value, sec)
            useStops(DurationStops.WATCH_INTERVAL_S) { text(it.toInt()) }
            value = settings.getWatchIntervalSec().toFloat()
            setValueText(text(value.toInt()))
            // Only a move by the user writes: a saved 12 s stays 12 s until then.
            onChange { v, fromUser -> setValueText(text(v.toInt())); if (fromUser) settings.setWatchIntervalSec(v.toInt()) }
        }
        // The Boxes-follow switch has no other screen: a saved "off" must stay changeable.
        val boxes = SwitchRow(this).apply {
            setTitle(getString(R.string.label_boxes_follow))
            setSummary(getString(R.string.label_boxes_follow_summary))
            isChecked = settings.isCameraBoxesFollow()
            onChange { settings.setCameraBoxesFollow(it) }
        }
        val shutterSound = SwitchRow(this).apply {
            setTitle(getString(R.string.label_shutter_sound))
            setSummary(getString(R.string.label_shutter_sound_summary))
            isChecked = settings.isShutterSound()
            onChange { settings.setShutterSound(it) }
        }
        val shutterVibrate = SwitchRow(this).apply {
            setTitle(getString(R.string.label_shutter_vibrate))
            setSummary(getString(R.string.label_shutter_vibrate_summary))
            isChecked = settings.isShutterVibrate()
            onChange { settings.setShutterVibrate(it) }
        }
        val advanced = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(interval)
            addView(boxes)
            addView(shutterSound)
            addView(shutterVibrate)
        }
        val header = text(getString(R.string.settings_head_advanced), 14f, bold = true).apply {
            setPadding(0, dp(12), 0, dp(12))
            minimumHeight = dp(48)
            gravity = android.view.Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val open = advanced.visibility != View.VISIBLE
                advanced.visibility = if (open) View.VISIBLE else View.GONE
                androidx.core.view.ViewCompat.setStateDescription(this, getString(if (open) R.string.expand else R.string.collapse))
            }
        }
        androidx.core.view.ViewCompat.setStateDescription(header, getString(R.string.collapse))
        col.addView(header)
        col.addView(advanced)
        return card(col.also { it.setPadding(dp(16), dp(14), dp(16), dp(6)) })
    }

    /** Brings every switch, count and permission line in line with what is saved. */
    private fun refresh() {
        val off = settings.getCommandsOff()
        for ((f, v) in familyViews) {
            val state = f.state(off)
            v.parent.isChecked = state != PhoneCommandFamily.State.ALL_OFF
            v.count.text = getString(R.string.phone_commands_family_count, f.members.count { it !in off }, f.members.size)
            // The switches are hidden from TalkBack, so the tappable rows say on or off.
            androidx.core.view.ViewCompat.setStateDescription(v.head, onOff(v.parent.isChecked))
            for ((c, sw) in v.members) {
                sw.isChecked = c !in off
                v.rows[c]?.let { androidx.core.view.ViewCompat.setStateDescription(it, onOff(sw.isChecked)) }
            }
            val line = PhoneCommandFamily.permissionLine(f.permission, permissionAllowed(f.permission))
            v.permission.text = line
            v.permission.visibility = if (line == null) View.GONE else View.VISIBLE
        }
    }

    private fun onOff(on: Boolean) = getString(if (on) R.string.settings_value_on else R.string.settings_value_off)

    private fun card(content: View) = MaterialCardView(this).apply {
        radius = dp(16).toFloat()
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
        addView(content)
    }

    private fun heading(s: String) = text(s, 14f, bold = true).apply {
        setPadding(0, dp(16), 0, dp(8))
        val tv = TypedValue()
        if (theme.resolveAttribute(androidx.appcompat.R.attr.colorPrimary, tv, true)) setTextColor(tv.data)
        androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
    }

    /** A title, the current value and a one-line summary in a tappable block; [onClick] gets a callback that re-reads the value. */
    private fun valueRow(titleRes: Int, summaryRes: Int, value: () -> String, onClick: (refresh: () -> Unit) -> Unit): View {
        val valueView = text("", 14f, secondary = true)
        fun refresh() { valueView.text = value() }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            isFocusable = true
            setBackgroundResource(selectableBackground())
            addView(text(getString(titleRes), 16f, bold = true))
            addView(valueView)
            addView(text(getString(summaryRes), 13f, secondary = true).apply { setPadding(0, dp(4), 0, 0) })
            setOnClickListener { onClick(::refresh) }
        }
        refresh()
        return body
    }

    /**
     * "Music app": which app plays when a request does not name one. Automatic (the default) uses the app
     * that has a live player (a media session), else the only one installed, else the phone asks once and
     * remembers the answer here. Shown inside the Music family.
     */
    private fun musicAppRow(): View {
        fun choices() = MusicAppChoices.choices(try { PlayLauncher.installed(this) } catch (e: Exception) { emptyList() }, getString(R.string.music_app_auto))
        return valueRow(R.string.music_app_title, R.string.music_app_summary, { MusicAppChoices.summary(choices(), settings.getMusicApp()) }) { refresh ->
            val list = choices()
            if (list.size == 1) AppLogger.i("MusicApp", "no music apps found")
            AlertDialog.Builder(this)
                .setTitle(R.string.music_app_title)
                .setSingleChoiceItems(list.map { it.label }.toTypedArray(), MusicAppChoices.selected(list, settings.getMusicApp())) { dialog, which ->
                    settings.setMusicApp(list[which].pkg)
                    AppLogger.i("MusicApp", "set to ${list[which].pkg.ifEmpty { "automatic" }}")
                    refresh()
                    dialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    /**
     * "Apps the assistant can open": tick the apps the assistant's own "open <app>" may start. Empty by
     * default. Your own spoken "open <app>" opens any app, and calls and texts are not affected.
     */
    private fun openAppsRow(): View {
        fun installed() = try { AppLauncher.launcherApps(this) } catch (e: Exception) { emptyList() }
        return valueRow(R.string.open_apps_title, R.string.open_apps_summary, { OpenAppsChoices.summary(installed(), settings.getAssistantOpenApps()) }) { refresh ->
            val apps = OpenAppsChoices.sorted(installed())
            val previous = settings.getAssistantOpenApps()
            val ticked = previous.filter { p -> apps.any { it.pkg == p } }.toMutableSet()
            AlertDialog.Builder(this)
                .setTitle(R.string.open_apps_title)
                .setMultiChoiceItems(apps.map { it.label }.toTypedArray(), BooleanArray(apps.size) { apps[it].pkg in ticked }) { _, which, checked ->
                    if (checked) ticked += apps[which].pkg else ticked -= apps[which].pkg
                }
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val keep = OpenAppsChoices.saved(apps, previous, ticked)
                    settings.setAssistantOpenApps(keep)
                    AppLogger.i("OpenApps", "assistant may open ${keep.size} apps")
                    refresh()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun selectableBackground(): Int {
        val tv = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        return tv.resourceId
    }

    private fun text(s: String, sp: Float, bold: Boolean = false, secondary: Boolean = false) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        val attr = if (secondary) android.R.attr.textColorSecondary else android.R.attr.textColorPrimary
        val tv = TypedValue()
        if (theme.resolveAttribute(attr, tv, true)) {
            if (tv.resourceId != 0) setTextColor(getColorStateList(tv.resourceId)) else setTextColor(tv.data)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}

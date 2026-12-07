package app.wakelark.settings

import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.slider.Slider
import app.wakelark.R
import app.wakelark.audio.ConnectedDevices
import app.wakelark.audio.Mic
import app.wakelark.audio.MicOverride
import app.wakelark.audio.WakeFilterMode
import app.wakelark.service.VoiceService
import app.wakelark.util.AppLogger
import app.wakelark.wakeword.DeviceBook
import app.wakelark.wakeword.KwsWakeWordEngine

/**
 * Settings, Wake word, Devices. One card per audio device that has connected, and "Phone alone". Each shows
 * the mic in use and why ("default", "calibrated 5 Nov", "set by you"), the learned gain with Reset, a Calibrate
 * button, the mic choice (Auto, Device mic, Phone mic), the road-noise filter (Auto, On, Off), the mic gain, and
 * three switches for that device: "Keep phone on when charging", "Keep listening when charging" and "Private"
 * (messages read aloud here). The first and last used to be global settings. A change is saved at once and the listener is told.
 * Built from the device book, not a layout file, so a new device shows up by connecting.
 */
class DevicesActivity : AppCompatActivity() {
    private lateinit var settings: SettingsManager
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = SettingsManager(this)
        supportActionBar?.apply {
            title = getString(R.string.devices_title)
            setDisplayHomeAsUpEnabled(true)
        }
        val pad = dp(16)
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        setContentView(ScrollView(this).apply { addView(list) })
    }

    override fun onResume() {
        super.onResume()
        build()
    }

    private fun build() {
        list.removeAllViews()
        KwsWakeWordEngine.gains.load(settings.getWakeProfiles())
        val book = DeviceStore.load(settings)
        val connected = ConnectedDevices.read(this)
        list.addView(text(getString(R.string.devices_intro), 14f, secondary = true).apply { setPadding(0, 0, 0, dp(12)) })
        // Connected devices first, then the rest by last seen, Phone alone last.
        val order = book.all().filter { !it.isPhone }.sortedWith(compareByDescending<DeviceBook.Device> { d -> connected.any { it.id == d.id } }.thenByDescending { it.lastSeenMs })
        for (d in order) list.addView(card(book, d, connected))
        book.get(DeviceBook.PHONE_ID)?.let { list.addView(card(book, it, connected)) }
    }

    private fun shortDate(ms: Long): String = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(ms)

    private fun card(book: DeviceBook, d: DeviceBook.Device, connected: List<DeviceBook.Connected>): MaterialCardView {
        val isConnected = d.isPhone || connected.any { it.id == d.id }
        val decision = book.decide(d, connected, app.wakelark.audio.MicGuardState.isSilent(d.id))
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(12)) }
        body.addView(text(if (d.isPhone) getString(R.string.devices_phone_alone) else d.name, 17f, bold = true))
        val status = buildString {
            if (!d.isPhone) append(if (isConnected) getString(R.string.devices_connected_now) else getString(R.string.devices_seen, shortDate(d.firstSeenMs), shortDate(d.lastSeenMs)))
        }
        if (status.isNotEmpty()) body.addView(text(status, 13f, secondary = true))
        body.addView(text(if (d.calibratedAtMs != null) getString(R.string.devices_calibrated, shortDate(d.calibratedAtMs)) else getString(R.string.devices_not_calibrated), 13f, secondary = true))
        body.addView(text(getString(R.string.devices_mic_line, decision.micLabel, decision.whyText { shortDate(it) }), 14f).apply { setPadding(0, dp(8), 0, 0) })
        // The mic guard moved a past connection to the phone mic; the next connect tries the device mic again.
        if (d.silentAtMs != null && decision.why != app.wakelark.audio.MicWhy.SILENT) {
            body.addView(text(getString(R.string.devices_mic_was_silent, shortDate(d.silentAtMs)), 13f, secondary = true))
        }

        // Learned gain and Reset.
        val key = if (d.isPhone) "phone" else (if (decision.mic == Mic.DEVICE) "headset" else "phone") + "+" + d.id
        val learned = KwsWakeWordEngine.gains.learnedDb(key)
        val gainRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        gainRow.addView(text(if (learned == null) getString(R.string.devices_learned_none) else getString(R.string.devices_learned_gain, "%.1f dB".format(java.util.Locale.US, learned)), 14f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        gainRow.addView(MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = getString(R.string.devices_reset)
            isEnabled = learned != null
            setOnClickListener {
                val cleared = KwsWakeWordEngine.gains.clearDevice(d.id)
                settings.setWakeProfiles(KwsWakeWordEngine.gains.dump())
                AppLogger.i(TAG, "Learned gain reset for ${d.id}: $cleared setups")
                Toast.makeText(this@DevicesActivity, R.string.devices_reset_done, Toast.LENGTH_SHORT).show()
                changed(); build()
            }
        })
        body.addView(gainRow)

        // Mic choice: Auto / Device mic / Phone mic. Phone alone has only the phone mic.
        if (!d.isPhone) {
            body.addView(label(R.string.devices_mic_choice))
            body.addView(radios(listOf(R.string.devices_mic_auto, R.string.devices_mic_device, R.string.devices_mic_phone), when (d.override) {
                MicOverride.AUTO -> 0; MicOverride.DEVICE -> 1; MicOverride.PHONE -> 2
            }) { i -> save(d.id) { it.copy(override = MicOverride.entries[i]) }; build() })
        }

        body.addView(label(R.string.devices_filter))
        body.addView(radios(listOf(R.string.wake_filter_auto, R.string.wake_filter_on, R.string.wake_filter_off), when (d.filter) {
            WakeFilterMode.AUTO -> 0; WakeFilterMode.ON -> 1; WakeFilterMode.OFF -> 2
        }) { i -> save(d.id) { it.copy(filter = WakeFilterMode.entries[i]) } })

        body.addView(label(R.string.devices_gain))
        body.addView(Slider(this).apply {
            valueFrom = DeviceBook.MIN_GAIN; valueTo = DeviceBook.MAX_GAIN; stepSize = 0.25f
            value = d.micGain.coerceIn(valueFrom, valueTo)
            addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) = Unit
                override fun onStopTrackingTouch(slider: Slider) { save(d.id) { it.copy(micGain = slider.value) } }
            })
        })

        // Keep the screen on, keep listening while charging (a car, a dock), and Private: messages are read aloud
        // only on a device marked private. Phone alone has none of the three (it is never private).
        if (!d.isPhone) {
            deviceSwitch(body, d, R.string.devices_keep_screen_on, R.string.devices_keep_screen_on_summary, d.keepScreenOn, "Keep phone on when charging") { dev, on -> dev.copy(keepScreenOn = on) }
            deviceSwitch(body, d, R.string.devices_no_sleep, R.string.devices_no_sleep_summary, d.noSleepCharging, "Keep listening when charging") { dev, on -> dev.copy(noSleepCharging = on) }
            deviceSwitch(body, d, R.string.devices_private, R.string.devices_private_summary, d.privateAudio, "Private (read aloud)") { dev, on -> dev.copy(privateAudio = on) }
        }

        body.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            // Calibration measures the setup in force: Phone alone only when no device mic is connected.
            val canCalibrate = isConnected && (!d.isPhone || connected.none { it.hasMic })
            text = getString(if (canCalibrate) R.string.devices_calibrate else R.string.devices_calibrate_connect)
            isEnabled = canCalibrate
            setOnClickListener {
                try {
                    startService(Intent(this@DevicesActivity, VoiceService::class.java).apply { action = VoiceService.ACTION_CALIBRATE_WAKE })
                    Toast.makeText(this@DevicesActivity, R.string.devices_calibrate_started, Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    AppLogger.e(TAG, "calibrate start failed", e)
                    Toast.makeText(this@DevicesActivity, R.string.devices_calibrate_failed, Toast.LENGTH_LONG).show()
                }
            }
        })
        return MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
            addView(body)
        }
    }

    private fun deviceSwitch(body: LinearLayout, d: DeviceBook.Device, title: Int, summary: Int, checked: Boolean, log: String, change: (DeviceBook.Device, Boolean) -> DeviceBook.Device) {
        body.addView(com.google.android.material.materialswitch.MaterialSwitch(this).apply {
            text = getString(title)
            isChecked = checked
            setPadding(0, dp(10), 0, 0)
            setOnCheckedChangeListener { _, on ->
                AppLogger.i(TAG, "$log: ${d.id} = $on")
                save(d.id) { change(it, on) }
            }
        })
        body.addView(text(getString(summary), 13f, secondary = true))
    }

    private fun save(id: String, f: (DeviceBook.Device) -> DeviceBook.Device) {
        KwsWakeWordEngine.devices.update(id, f)
        changed()
    }

    /** Persist the book and tell the running listener. */
    private fun changed() {
        DeviceStore.save(settings)
        try { startService(Intent(this, VoiceService::class.java).apply { action = VoiceService.ACTION_REFRESH_SETTINGS }) }
        catch (e: Exception) { AppLogger.w(TAG, "refresh not sent: ${e.javaClass.simpleName}") }
    }

    private fun radios(labels: List<Int>, checked: Int, onPick: (Int) -> Unit): RadioGroup = RadioGroup(this).apply {
        orientation = RadioGroup.HORIZONTAL
        val ids = labels.map { View.generateViewId() }
        labels.forEachIndexed { i, l -> addView(RadioButton(context).apply { id = ids[i]; text = getString(l); minHeight = dp(48); minWidth = dp(48); setPadding(dp(8), 0, dp(12), 0) }) }
        check(ids[checked.coerceIn(0, ids.size - 1)])
        setOnCheckedChangeListener { _, id -> ids.indexOf(id).takeIf { it >= 0 }?.let(onPick) }
    }

    private fun label(res: Int) = text(getString(res), 13f, bold = true).apply { setPadding(0, dp(10), 0, 0) }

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

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    private companion object { const val TAG = "DevicesActivity" }
}

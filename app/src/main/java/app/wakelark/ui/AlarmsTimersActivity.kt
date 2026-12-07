package app.wakelark.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.card.MaterialCardView
import app.wakelark.R
import app.wakelark.alarms.AlarmsList
import app.wakelark.timers.StopwatchCommand
import app.wakelark.timers.StopwatchManager
import app.wakelark.timers.TimerManager

/**
 * Alarms & timers: Wakelark's own alarms, timers, reminders and the stopwatch, nothing from other apps and no row for the
 * phone's next alarm ([AlarmsList] decides the rows). Each row has an icon for its kind, the label, the time it rings or
 * the time left (updated every second while the screen is open) and a delete button; a running stopwatch also has Lap and Stop.
 * Built in code like the other list pages, so rows come and go without a layout file.
 */
class AlarmsTimersActivity : AppCompatActivity() {
    private val navDrawer by lazy { app.wakelark.ui.NavDrawer(this, R.id.nav_timers) }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        navDrawer.watch(ev)
        return super.dispatchTouchEvent(ev)
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var list: LinearLayout
    private lateinit var empty: TextView
    private var shownKeys: List<String> = emptyList()
    private val details = mutableMapOf<String, TextView>()

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(text(getString(R.string.alarms_timers_note), 14f, secondary = true).apply { setPadding(0, 0, 0, dp(12)) })
        empty = text(getString(R.string.alarms_timers_empty), 18f).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(48), 0, dp(48))
            visibility = View.GONE
        }
        root.addView(empty, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        setContentView(ScrollView(this).apply { addView(root) })
        navDrawer.install(getString(R.string.alarms_timers_title))
    }

    override fun onResume() {
        super.onResume()
        navDrawer.refresh()
        shownKeys = emptyList()  // rebuild: timers may have changed while the screen was away
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    private fun refresh() {
        val rows = AlarmsList.rows(TimerManager.list(this), StopwatchManager.state(this), System.currentTimeMillis())
        empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        val keys = rows.map { it.key }
        if (keys != shownKeys) {
            shownKeys = keys
            details.clear()
            list.removeAllViews()
            rows.forEach { list.addView(card(it)) }
        } else {
            rows.forEach { r -> details[r.key]?.takeIf { it.text != r.detail }?.text = r.detail }
        }
    }

    private fun card(r: AlarmsList.Row): View {
        val card = MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
            radius = dp(12).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(72)
            setPadding(dp(16), dp(8), dp(8), dp(8))
        }
        val (icon, kindName) = when (r.kind) {
            AlarmsList.Kind.ALARM -> R.drawable.ic_alarm_clock to R.string.alarms_timers_icon_alarm
            AlarmsList.Kind.TIMER -> R.drawable.ic_hourglass to R.string.alarms_timers_icon_timer
            AlarmsList.Kind.REMINDER -> R.drawable.ic_bell to R.string.alarms_timers_icon_reminder
            AlarmsList.Kind.STOPWATCH -> R.drawable.ic_stopwatch to R.string.alarms_timers_icon_stopwatch
        }
        row.addView(ImageView(this).apply {
            setImageResource(icon)
            contentDescription = getString(kindName)
            imageTintList = themeColors(android.R.attr.textColorPrimary)
        }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(16) })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(r.title, 17f, bold = true))
        val detail = text(r.detail, 15f, secondary = true)
        details[r.key] = detail
        texts.addView(detail)
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (r.running) {
            row.addView(iconButton(R.drawable.ic_flag, getString(R.string.alarms_timers_lap_stopwatch)) {
                StopwatchManager.run(this, StopwatchCommand.LAP)
                app.wakelark.state.ActionLog.done("ui", "stopwatch_lap", "")
                refresh()
            })
            row.addView(iconButton(R.drawable.ic_stop_square, getString(R.string.alarms_timers_stop_stopwatch)) {
                StopwatchManager.run(this, StopwatchCommand.STOP)
                app.wakelark.state.ActionLog.done("ui", "stopwatch_stop", "")
                refresh()
            })
        }
        row.addView(iconButton(R.drawable.ic_trash, AlarmsList.deleteDescription(r)) { delete(r) })
        card.addView(row)
        return card
    }

    private fun delete(r: AlarmsList.Row) {
        if (r.kind == AlarmsList.Kind.STOPWATCH) StopwatchManager.clear(this)
        else TimerManager.list(this).firstOrNull { it.id == r.timerId }?.let {
            TimerManager.cancel(this, it)
            // Stops a spoken repeat that was waiting on it, as the notification's Cancel does.
            TimerManager.Hub.onDismissed?.invoke(it.id)
        }
        app.wakelark.state.ActionLog.done("ui", "delete_${r.kind.name.lowercase()}", r.title)
        list.announceForAccessibility(getString(R.string.alarms_timers_deleted))
        refresh()
    }

    /** 48 dp touch target, tinted for the theme, described for TalkBack. */
    private fun iconButton(res: Int, description: String, onClick: () -> Unit) = ImageButton(this).apply {
        setImageResource(res)
        contentDescription = description
        background = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless)).let { a -> a.getDrawable(0).also { a.recycle() } }
        imageTintList = themeColors(android.R.attr.textColorPrimary)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(12), dp(12), dp(12), dp(12))
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        setOnClickListener { onClick() }
    }

    private fun themeColors(attr: Int): android.content.res.ColorStateList? {
        val tv = TypedValue()
        if (!theme.resolveAttribute(attr, tv, true)) return null
        return if (tv.resourceId != 0) getColorStateList(tv.resourceId) else android.content.res.ColorStateList.valueOf(tv.data)
    }

    private fun text(s: String, sp: Float, bold: Boolean = false, secondary: Boolean = false) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        themeColors(if (secondary) android.R.attr.textColorSecondary else android.R.attr.textColorPrimary)?.let { setTextColor(it) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

}

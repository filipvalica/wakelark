package app.wakelark.alerts

import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import app.wakelark.R

/**
 * Alerts: the last week of alerts from the server, newest first, since a notification shade is
 * not a record. An open question shows its answers as buttons. A line at the top says when the
 * server has not been reachable. Built in code like the Alarms & timers screen.
 */
class AlertsActivity : AppCompatActivity() {
    private val navDrawer by lazy { app.wakelark.ui.NavDrawer(this, R.id.nav_alerts) }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        navDrawer.watch(ev)
        return super.dispatchTouchEvent(ev)
    }

    private lateinit var list: LinearLayout
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(16)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        status = text("", 14f, secondary = true).apply { setPadding(0, 0, 0, dp(12)) }
        root.addView(status)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        setContentView(ScrollView(this).apply { addView(root) })
        navDrawer.install(getString(R.string.alerts_screen))
    }

    override fun onResume() {
        super.onResume()
        AlertCenter.onChanged = { refresh(); app.wakelark.ui.NavDrawer.alertsSeen(this) }
        app.wakelark.ui.NavDrawer.alertsSeen(this)
        refresh()
    }

    override fun onPause() {
        AlertCenter.onChanged = null
        super.onPause()
    }

    private fun refresh() {
        val down = AlertCenter.unreachableSince(this)
        status.text = if (down != null) getString(R.string.alerts_unreachable, down) else getString(R.string.alerts_note)
        list.removeAllViews()
        primaryColors = themeColors(android.R.attr.textColorPrimary)
        secondaryColors = themeColors(android.R.attr.textColorSecondary)
        val kept = AlertCenter.kept(this)
        if (kept.isEmpty()) {
            list.addView(text(getString(R.string.alerts_empty), 18f).apply { gravity = Gravity.CENTER; setPadding(0, dp(48), 0, dp(48)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            return
        }
        kept.forEach { list.addView(card(it)) }
    }

    private fun card(a: Alert): View {
        val card = MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
            radius = dp(12).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(12)) }
        val day = android.text.format.DateFormat.getMediumDateFormat(this).format(java.util.Date(a.ts * 1000))
        col.addView(text("$day ${AlertCenter.clock(this, a.ts)}${if (a.source.isNotBlank()) " · ${a.source}" else ""}", 13f, secondary = true))
        col.addView(text(a.text, 16f).apply { setTextIsSelectable(true) })
        if (a.answered != null) col.addView(text(getString(R.string.alerts_answered, a.answered), 14f, bold = true))
        else if (a.open) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
            a.options.forEachIndexed { i, label ->
                // One filled button per card: the first option; the rest are outlined.
                val style = if (i == 0) com.google.android.material.R.attr.materialButtonStyle
                    else com.google.android.material.R.attr.materialButtonOutlinedStyle
                row.addView(MaterialButton(this, null, style).apply {
                    text = label
                    setOnClickListener { v ->
                        v.isEnabled = false
                        AlertCenter.answer(this@AlertsActivity, a.qid!!, i) { line ->
                            Toast.makeText(this@AlertsActivity, line, Toast.LENGTH_SHORT).show()
                            refresh()
                        }
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
            }
            col.addView(row)
        }
        card.addView(col)
        return card
    }

    private fun themeColors(attr: Int): android.content.res.ColorStateList? {
        val tv = TypedValue()
        if (!theme.resolveAttribute(attr, tv, true)) return null
        return if (tv.resourceId != 0) getColorStateList(tv.resourceId) else android.content.res.ColorStateList.valueOf(tv.data)
    }

    // Resolved once per refresh, not once per TextView.
    private var primaryColors: android.content.res.ColorStateList? = null
    private var secondaryColors: android.content.res.ColorStateList? = null

    private fun text(s: String, sp: Float, bold: Boolean = false, secondary: Boolean = false) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        (if (secondary) secondaryColors else primaryColors)?.let { setTextColor(it) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

}

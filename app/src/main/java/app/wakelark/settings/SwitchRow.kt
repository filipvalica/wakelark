package app.wakelark.settings

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import app.wakelark.R
import com.google.android.material.materialswitch.MaterialSwitch

/**
 * One on/off setting: name, an optional line under it, and a switch. The whole row is the
 * touch target (a bare switch is 48 dp wide), and TalkBack reads it as one switch.
 * An optional (i) ([InfoButton]) opens a longer explanation: give the row `app:rowInfo`.
 * XML: `<app.wakelark.settings.SwitchRow android:id=... app:rowTitle=... app:rowSummary=... />`.
 */
class SwitchRow @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {
    private val titleView: TextView
    val summaryView: TextView
    val switch: MaterialSwitch

    var isChecked: Boolean
        get() = switch.isChecked
        set(v) { switch.isChecked = v }

    init {
        orientation = HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        minimumHeight = (56 * resources.displayMetrics.density).toInt()
        setPadding(0, (12 * resources.displayMetrics.density).toInt(), 0, (12 * resources.displayMetrics.density).toInt())
        android.view.LayoutInflater.from(context).inflate(R.layout.view_switch_row, this, true)
        titleView = findViewById(R.id.row_title)
        summaryView = findViewById(R.id.row_summary)
        switch = findViewById(R.id.row_switch)
        val a = context.obtainStyledAttributes(attrs, R.styleable.SwitchRow)
        try {
            titleView.text = a.getString(R.styleable.SwitchRow_rowTitle)
            setSummary(a.getString(R.styleable.SwitchRow_rowSummary))
            findViewById<InfoButton>(R.id.row_info).bind(titleView.text, a.getString(R.styleable.SwitchRow_rowInfo))
        } finally { a.recycle() }
        // Several rows share these inner ids; their state comes from preferences, never from a saved view state.
        isSaveEnabled = false
        listOf(titleView, summaryView, switch).forEach { it.isSaveEnabled = false }
        isClickable = true
        isFocusable = true
        setOnClickListener { switch.toggle() }
        ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Switch"
                info.isCheckable = true
                info.isChecked = switch.isChecked
            }
        })
    }

    /** Text of the row, for dialogs and accessibility. */
    fun setTitle(text: CharSequence) { titleView.text = text }

    fun setSummary(text: CharSequence?) {
        summaryView.text = text
        summaryView.visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    /** Listener on the switch; the row's own click only toggles it. */
    fun onChange(listener: (Boolean) -> Unit) {
        switch.setOnCheckedChangeListener { _, on -> listener(on) }
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        switch.isEnabled = enabled
        alpha = if (enabled) 1f else 0.5f
    }
}

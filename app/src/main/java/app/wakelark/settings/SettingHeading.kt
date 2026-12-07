package app.wakelark.settings

import android.content.Context
import android.util.AttributeSet
import android.widget.LinearLayout
import android.widget.TextView
import app.wakelark.R

/**
 * The name of a setting that is chosen with radio buttons underneath (Patience, Interrupting,
 * Cue style, Saving notes), with the optional (i) of [InfoButton]. XML:
 * `<app.wakelark.settings.SettingHeading app:rowTitle=... app:rowInfo=... />`.
 */
class SettingHeading @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {
    private val titleView: TextView
    private val info: InfoButton

    init {
        orientation = HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        android.view.LayoutInflater.from(context).inflate(R.layout.view_setting_heading, this, true)
        titleView = findViewById(R.id.row_title)
        info = findViewById(R.id.row_info)
        isSaveEnabled = false
        val a = context.obtainStyledAttributes(attrs, R.styleable.SettingHeading)
        try {
            titleView.text = a.getString(R.styleable.SettingHeading_rowTitle)
            info.bind(titleView.text, a.getString(R.styleable.SettingHeading_rowInfo))
        } finally { a.recycle() }
        // Reads as a heading to TalkBack's "next heading" navigation.
        androidx.core.view.ViewCompat.setAccessibilityHeading(titleView, true)
    }

    fun setTitle(text: CharSequence) { titleView.text = text }
}

package app.wakelark.settings

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatImageButton
import app.wakelark.R
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * The (i) next to a setting whose one-line summary is not enough. A tap opens a short dialog:
 * what it does, when to change it, the tradeoff (3 to 5 plain sentences). 48 dp target, and
 * TalkBack reads it as "More about <setting>". SwitchRow, SliderRow and [SettingHeading] each
 * hold one and show it when they are given a `rowInfo` text; this is the single component and
 * the single dialog behind all of them.
 */
class InfoButton @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : AppCompatImageButton(context, attrs) {
    init {
        setImageResource(R.drawable.ic_set_info)
        val d = resources.displayMetrics.density
        minimumWidth = (48 * d).toInt()
        minimumHeight = (48 * d).toInt()
        setPadding((12 * d).toInt(), (12 * d).toInt(), (12 * d).toInt(), (12 * d).toInt())
        scaleType = ScaleType.FIT_CENTER
        val tv = android.util.TypedValue()
        if (context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)) setBackgroundResource(tv.resourceId)
        else background = null
        imageTintList = android.content.res.ColorStateList.valueOf(MaterialColors.getColor(context, android.R.attr.textColorSecondary, 0))
        isSaveEnabled = false
        visibility = GONE
    }

    /** Shows the button for [title]'s setting, opening [body] in a dialog. A blank [body] hides it. */
    fun bind(title: CharSequence, body: CharSequence?) {
        if (body.isNullOrBlank()) { visibility = GONE; return }
        visibility = VISIBLE
        contentDescription = context.getString(R.string.info_more_about, title)
        setOnClickListener { show(context, title, body) }
    }

    companion object {
        fun show(context: Context, title: CharSequence, body: CharSequence) {
            MaterialAlertDialogBuilder(context)
                .setTitle(title)
                .setMessage(body)
                .setPositiveButton(R.string.info_got_it, null)
                .show()
        }
    }
}

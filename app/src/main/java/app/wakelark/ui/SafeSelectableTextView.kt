package app.wakelark.ui

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView

/** A selectable TextView. Does NOT guard the framework ClipboardManager.hasPrimaryClip NPE. */
class SafeSelectableTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle
) : AppCompatTextView(context, attrs, defStyleAttr) {

    init {
        setTextIsSelectable(true)
    }
}

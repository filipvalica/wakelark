package app.wakelark.settings

import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import com.google.android.material.color.MaterialColors
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView

/** The text of a radio choice: the label, and its description on the line under it, in the same button. Pure. */
object RadioText {
    fun joined(label: CharSequence, description: CharSequence?): String =
        if (description.isNullOrBlank()) label.toString() else "$label\n${description.toString().trim()}"

    /** Where the description starts inside [joined], or -1 when there is none. */
    fun descriptionStart(label: CharSequence, description: CharSequence?): Int =
        if (description.isNullOrBlank()) -1 else label.length + 1
}

/**
 * Puts each radio button on the same line as its label and description (requested 2026-11-03
 * 14:22, "Cue style": the button sat on its own line, away from its words). The layouts have a
 * RadioButton followed by a note TextView; this makes the note part of the button's own text, so
 * the circle sits beside both. The note view stays in the tree (code elsewhere sets its text and
 * looks it up by id) but in a hidden holder, and a change to it, or to the label, updates the
 * button. Run once per screen after the texts are first set.
 */
object RadioDescriptions {
    fun attachAll(root: View) {
        if (root is RadioGroup) attach(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) attachAll(root.getChildAt(i))
    }

    private fun attach(group: RadioGroup) {
        val holder = LinearLayout(group.context).apply { visibility = View.GONE }
        var i = 0
        while (i < group.childCount - 1) {
            val radio = group.getChildAt(i) as? RadioButton
            val note = group.getChildAt(i + 1) as? TextView
            if (radio == null || note == null || note is RadioButton) { i++; continue }
            group.removeViewAt(i + 1)
            holder.addView(note)
            bind(radio, note)
            i++
        }
        val parent = group.parent as? ViewGroup
        if (holder.childCount > 0 && parent != null) parent.addView(holder, parent.indexOfChild(group) + 1)
    }

    private fun bind(radio: RadioButton, note: TextView) {
        var label: CharSequence = radio.text
        var applying = false
        fun apply() {
            applying = true
            radio.text = compose(radio, label, note.text)
            applying = false
        }
        radio.gravity = Gravity.TOP or Gravity.START
        radio.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (applying) return
                label = s?.toString().orEmpty()
                apply()
            }
        })
        note.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = apply()
        })
        apply()
    }

    private fun compose(radio: RadioButton, label: CharSequence, description: CharSequence?): CharSequence {
        val start = RadioText.descriptionStart(label, description)
        if (start < 0) return label
        val secondary = MaterialColors.getColorOrNull(radio.context, android.R.attr.textColorSecondary)
        return SpannableStringBuilder(RadioText.joined(label, description)).apply {
            setSpan(RelativeSizeSpan(0.85f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (secondary != null) setSpan(ForegroundColorSpan(secondary), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}

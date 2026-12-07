package app.wakelark.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import com.google.android.material.textfield.TextInputLayout
import app.wakelark.R
import app.wakelark.settings.AssistantName

/**
 * Puts the assistant's name into resource text. Layouts and strings.xml say "Isaac"; Android
 * cannot read a setting from a resource, so labels are rewritten once the layout is inflated
 * and code-built text goes through [named]. With the default name nothing changes.
 */
object AssistantNameUi {
    fun personalize(context: Context, text: String): String =
        AssistantName.personalize(text, AssistantName.current, context.getString(R.string.app_name))

    /** Why [typed] is not a name: a command word it contains, or the general rule. */
    fun nameError(context: Context, typed: String): String =
        AssistantName.commandWord(typed)?.let { context.getString(R.string.assistant_name_command_word, it) }
            ?: context.getString(R.string.assistant_name_invalid)

    /**
     * Under a name field (Settings and the guided setup): the error when [typed] is not a name,
     * else null, and the line saying which listener its wake phrase will use. A name the keyword
     * model cannot spell falls back to Google speech recognition, which pauses other audio, so
     * the user is told rather than finding out from a paused audiobook.
     */
    fun nameStatus(context: Context, typed: String, onDevice: Boolean): Pair<String?, String> {
        val name = AssistantName.clean(typed) ?: return nameError(context, typed) to ""
        return null to when {
            !onDevice -> context.getString(R.string.assistant_name_off_device)
            AssistantName.isDefault(name) -> context.getString(R.string.assistant_name_default)
            app.wakelark.wakeword.KwsWakeWordEngine.supports(context, AssistantName.wakePhrase(name), name) -> context.getString(R.string.assistant_name_on_device, name)
            else -> context.getString(R.string.assistant_name_google, name)
        }
    }

    /** getString with the assistant's name in it. */
    fun named(context: Context, resId: Int, vararg args: Any): String =
        personalize(context, if (args.isEmpty()) context.getString(resId) else context.getString(resId, *args))

    /** True when [v] sits inside a TextInputLayout, which owns the hint. */
    private fun inTextInputLayout(v: View): Boolean {
        var p: android.view.ViewParent? = v.parent
        while (p != null) { if (p is TextInputLayout) return true; p = p.parent }
        return false
    }

    /**
     * Leave [v] and its children alone: code sets its text with the name already in it, and
     * may mean the literal "Isaac". Settings' name status says a new name is less reliable
     * than "Hey Isaac"; the walker rewrote that to "less reliable than Hey Max" after a rename.
     */
    fun keep(v: View) = v.setTag(R.id.tag_assistant_keep, true)

    /**
     * Every label and hint under [root]; what the user typed into a field is left alone.
     * Safe to call again after a rename (onResume): each view keeps its original text and
     * what was last written, and is redone only if code has not set new text since. Lists
     * (the chat) are skipped: a message that says "Isaac" is content, not a label.
     */
    fun apply(root: View) {
        val ctx = root.context
        fun redo(v: View, key: Int, now: CharSequence?, set: (String) -> Unit) {
            @Suppress("UNCHECKED_CAST")
            val tag = v.getTag(key) as? Pair<String, String>
            val original = when {
                tag != null && now?.toString() == tag.second -> tag.first
                now != null && now.contains(AssistantName.DEFAULT) -> now.toString()
                else -> return
            }
            val out = personalize(ctx, original)
            v.setTag(key, original to out)
            if (out != now?.toString()) set(out)
        }
        fun walk(v: View) {
            if (v.getTag(R.id.tag_assistant_keep) == true) return
            if (v is TextInputLayout) redo(v, R.id.tag_assistant_hint, v.hint) { v.hint = it }
            else if (v is TextView) {
                // A field inside a TextInputLayout: the layout holds the label, done above.
                if (!(v is EditText && inTextInputLayout(v))) redo(v, R.id.tag_assistant_hint, v.hint) { v.hint = it }
                if (v !is EditText) redo(v, R.id.tag_assistant_text, v.text) { v.text = it }
            }
            if (v is androidx.recyclerview.widget.RecyclerView) return
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
    }
}

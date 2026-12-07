package app.wakelark.ui

import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import app.wakelark.R
import app.wakelark.api.Tasks
import app.wakelark.settings.SettingsManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.launch

/**
 * Tasks (api/Tasks, `GET /v1/tasks`): a card per task with its due date, priority and a "waiting on you" marker, a Done button
 * that asks first, and a tap on the card to add a note. The sort is kept in settings. Anything the task source refuses is shown
 * at the top until the next action. Built in code like the Skills screen.
 */
class TasksActivity : AppCompatActivity() {
    private val navDrawer by lazy { NavDrawer(this, R.id.nav_tasks) }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        navDrawer.watch(ev)
        return super.dispatchTouchEvent(ev)
    }

    private lateinit var sortButton: MaterialButton
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private val settings by lazy { SettingsManager.getInstance(this) }
    private var loaded: Tasks.Loaded? = null
    /** What the task source refused on the last Done or note; it outranks the empty-list line and goes with the next action. */
    private var actionError: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(16)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        sortButton = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            setOnClickListener { pickSort() }
        }
        root.addView(sortButton)
        status = text("", 14f, secondary = true).apply { setPadding(0, dp(8), 0, dp(8)) }
        root.addView(status)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        setContentView(ScrollView(this).apply { addView(root) })
        navDrawer.install(getString(R.string.tasks_title))
    }

    override fun onResume() {
        super.onResume()
        navDrawer.refresh()
        reload()
    }

    private fun reload() {
        lifecycleScope.launch {
            val l = Tasks.load(settings.getServerUrl(), settings.getApiToken())
            if (l != null && l.enabled) Tasks.logLoaded(l)
            loaded = l
            show()
        }
    }

    private fun sortLabel(by: String) = getString(when (by) {
        "priority" -> R.string.tasks_sort_priority
        "waiting" -> R.string.tasks_sort_waiting
        "updated" -> R.string.tasks_sort_updated
        else -> R.string.tasks_sort_due
    })

    private fun pickSort() {
        AlertDialog.Builder(this)
            .setItems(Tasks.SORTS.map { sortLabel(it) }.toTypedArray()) { _, i -> settings.setTasksSort(Tasks.SORTS[i]); show() }
            .show()
    }

    private fun show() {
        sortButton.text = getString(R.string.tasks_sort, sortLabel(settings.getTasksSort()))
        list.removeAllViews()
        val l = loaded
        // The line at the top: a refused action (kept until the next one), else why the list is empty or could not be read.
        if (l == null) { status.text = getString(R.string.tasks_unavailable); return }
        if (!l.enabled) { status.text = ""; return }
        if (!actionError.isNullOrEmpty()) status.text = actionError
        else status.text = l.error ?: if (l.tasks.isEmpty()) getString(R.string.tasks_empty) else ""
        Tasks.sorted(l.tasks, settings.getTasksSort()).forEach { list.addView(card(it)) }
    }

    private fun card(t: Tasks.Task): MaterialCardView {
        val card = MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
            radius = dp(12).toFloat()
            cardElevation = 0f
            strokeWidth = dp(if (t.waitingOnYou) 2 else 1)
            isClickable = true
            isFocusable = true
            setOnClickListener { askNote(t) }
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; minimumHeight = dp(72); setPadding(dp(16), dp(12), dp(16), dp(8)) }
        col.addView(text(t.title, 17f, bold = true))
        val meta = listOfNotNull(
            t.due?.let { getString(R.string.tasks_due, it.take(10)) },
            when (t.priority) { "high" -> R.string.tasks_priority_high; "med" -> R.string.tasks_priority_med; "low" -> R.string.tasks_priority_low; else -> null }?.let { getString(it) },
            getString(R.string.tasks_waiting).takeIf { t.waitingOnYou },
        ).joinToString(", ")
        if (meta.isNotEmpty()) col.addView(text(meta, 14f, secondary = true))
        t.decision?.let { col.addView(text(it, 14f, secondary = true).apply { setPadding(0, dp(4), 0, 0) }) }
        col.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            setText(R.string.tasks_done)
            setOnClickListener { askDone(t) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = android.view.Gravity.END })
        card.addView(col)
        return card
    }

    /** The confirm button is "Mark done", not "Done": a tap meant for it must not be able to land on the row's own button behind the dialog. */
    private fun askDone(t: Tasks.Task) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.tasks_done_ask, t.title))
            .setPositiveButton(R.string.tasks_mark_done) { _, _ -> write(t, "done", "") }
            .setNegativeButton(R.string.tasks_cancel, null)
            .show()
    }

    private fun askNote(t: Tasks.Task) {
        val input = EditText(this).apply { hint = getString(R.string.tasks_note_hint); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.tasks_note_title, t.title))
            .setView(input, dp(20), dp(8), dp(20), 0)
            .setPositiveButton(R.string.tasks_save_note) { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let { write(t, "note", it) } }
            .setNegativeButton(R.string.tasks_cancel, null)
            .show()
    }

    private fun write(t: Tasks.Task, verb: String, text: String) {
        lifecycleScope.launch {
            val err = Tasks.write(settings.getServerUrl(), settings.getApiToken(), t.id, verb, text)
            actionError = err
            if (err == null) reload() else show()
        }
    }

    private fun text(s: String, sp: Float, bold: Boolean = false, secondary: Boolean = false) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        val tv = TypedValue()
        if (theme.resolveAttribute(if (secondary) android.R.attr.textColorSecondary else android.R.attr.textColorPrimary, tv, true))
            setTextColor(if (tv.resourceId != 0) getColorStateList(tv.resourceId) else android.content.res.ColorStateList.valueOf(tv.data))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}

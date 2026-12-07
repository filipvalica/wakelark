package app.wakelark.settings

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.text.Editable
import android.text.TextWatcher
import com.google.android.material.color.MaterialColors
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import app.wakelark.R
import app.wakelark.navigation.ActivityStarter
import app.wakelark.util.AppLogger
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

/**
 * Search at the top of the Settings list, and "take me to that setting": a result, or
 * `[[do: open setting <label>]]`, opens the setting's page scrolled to its row, folds an
 * Advanced section open if the row is inside one, and highlights the row for a moment. What is
 * searchable is [SettingsCatalog]; the ranking is [SettingsSearch].
 *
 * Phone commands & camera is its own screen: a result there opens that screen (no scroll).
 */
class SettingsNavigator(
    private val activity: AppCompatActivity,
    private val hub: LinearLayout,
    private val scroll: ScrollView,
    private val showPage: (SettingsPage) -> Unit,
) {
    private val catalog = SettingsCatalog(activity)
    private val rows by lazy { catalog.rows() }
    private val items by lazy { rows.map { it.item() } }
    private lateinit var searchBox: TextInputLayout
    private lateinit var results: LinearLayout

    /** Call after the list is built: puts the search box and the (hidden) results above the category rows. */
    fun install() {
        searchBox = activity.layoutInflater.inflate(R.layout.view_settings_search, hub, false) as TextInputLayout
        val edit = searchBox.editText as TextInputEditText
        results = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        hub.addView(searchBox, 0)
        hub.addView(results, 1)
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = showResults(s?.toString().orEmpty())
        })
        edit.setOnEditorActionListener { v, _, _ ->
            (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
            true
        }
    }

    private fun showResults(query: String) {
        val searching = query.isNotBlank()
        for (i in 0 until hub.childCount) {
            val v = hub.getChildAt(i)
            if (v !== searchBox && v !== results) v.visibility = if (searching) View.GONE else View.VISIBLE
        }
        results.visibility = if (searching) View.VISIBLE else View.GONE
        results.removeAllViews()
        if (!searching) return
        val hits = SettingsSearch.search(items, query)
        if (hits.isEmpty()) {
            results.addView(TextView(activity).apply {
                setText(R.string.settings_search_none)
                setPadding(dp(16), dp(16), dp(16), dp(16))
            })
            return
        }
        for (h in hits) {
            val row = rows.first { it.key == h.item.key }
            val v = activity.layoutInflater.inflate(R.layout.view_nav_row, results, false)
            v.findViewById<ImageView>(R.id.nav_icon).setImageResource(row.page.icon)
            v.findViewById<TextView>(R.id.nav_title).text = row.label
            v.findViewById<TextView>(R.id.nav_summary).text = activity.getString(R.string.settings_result_in_page, activity.getString(row.page.title))
            v.contentDescription = "${row.label}. ${activity.getString(R.string.settings_result_in_page, activity.getString(row.page.title))}"
            v.setOnClickListener { open(row.key) }
            results.addView(v)
        }
    }

    /** Opens the page of [key] with its row in view and highlighted. False when there is no such setting. */
    fun open(key: String): Boolean {
        val row = rows.firstOrNull { it.key == key } ?: return false
        searchBox.editText?.setText("")
        if (row.page == SettingsPage.PHONE_COMMANDS) {
            activity.startActivity(Intent(activity, PhoneCommandsActivity::class.java))
            return true
        }
        showPage(row.page)
        if (row.rowId != 0) scroll.post { scroll.post { reveal(row.rowId, row.label) } }
        return true
    }

    /** Opens the setting a start intent names ([intentFor]); the extra is consumed so a restart does not repeat it. */
    fun openFromIntent(intent: Intent?) {
        val key = intent?.getStringExtra(EXTRA_SETTING) ?: return
        intent.removeExtra(EXTRA_SETTING)
        if (!open(key)) AppLogger.w(TAG, "no setting with key $key")
    }

    private fun reveal(rowId: Int, label: String) {
        val view = activity.findViewById<View>(rowId) ?: return
        var p: android.view.ViewParent? = view.parent
        val root = scroll.getChildAt(0)
        while (p is View && p !== root) {
            val parentView: View = p
            val name = try { activity.resources.getResourceEntryName(parentView.id) } catch (_: Exception) { "" }
            if (parentView.visibility != View.VISIBLE && name.startsWith("adv_") && name.endsWith("_body")) {
                parentView.visibility = View.VISIBLE
                val arrow = activity.resources.getIdentifier(name.removeSuffix("_body") + "_arrow", "id", activity.packageName)
                if (arrow != 0) activity.findViewById<View>(arrow)?.rotation = 0f
            }
            p = parentView.parent
        }
        scroll.post {
            if (view.visibility != View.VISIBLE) return@post
            var y = 0
            var v: View = view
            while (v !== root && v.parent is View) { y += v.top; v = v.parent as View }
            scroll.smoothScrollTo(0, (y - dp(24)).coerceAtLeast(0))
            highlight(view)
            view.announceForAccessibility(label)
        }
    }

    private fun highlight(view: View) {
        val base = MaterialColors.getColor(activity, androidx.appcompat.R.attr.colorPrimary, 0xFFE07A30.toInt())
        // Opened again while the first highlight still shows: the tint is not the original, so the first one is kept in a tag.
        val held = view.getTag(R.id.tag_highlight_original) as? Array<*>
        val original = if (held != null) held[0] as? android.graphics.drawable.Drawable
            else view.background.also { view.setTag(R.id.tag_highlight_original, arrayOf(it)) }
        view.setBackgroundColor(ColorUtils.setAlphaComponent(base, HIGHLIGHT_ALPHA))
        view.postDelayed({
            ValueAnimator.ofInt(HIGHLIGHT_ALPHA, 0).setDuration(FADE_MS).apply {
                addUpdateListener { view.setBackgroundColor(ColorUtils.setAlphaComponent(base, it.animatedValue as Int)) }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) { view.background = original; view.setTag(R.id.tag_highlight_original, null) }
                })
                start()
            }
        }, HOLD_MS)
    }

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "SettingsNav"
        const val EXTRA_SETTING = "open_setting"
        /** Sent by the voice service after it changes a setting; an open Settings screen reloads to show it. */
        const val ACTION_SETTING_CHANGED = "app.wakelark.SETTING_CHANGED"
        private const val HIGHLIGHT_ALPHA = 70
        private const val HOLD_MS = 1500L
        private const val FADE_MS = 600L

        fun intentFor(context: Context, key: String): Intent =
            Intent(context, SettingsActivity::class.java).putExtra(EXTRA_SETTING, key)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        fun changed(context: Context, key: String) =
            context.sendBroadcast(Intent(ACTION_SETTING_CHANGED).setPackage(context.packageName).putExtra(EXTRA_SETTING, key))

        /** Starts Settings at [key] when Android lets a service open a screen right now; false means it would be refused silently. */
        fun openFromService(context: Context, key: String): Boolean {
            if (!ActivityStarter.canOpenNow(context)) return false
            return try { context.startActivity(intentFor(context, key)); true } catch (e: Exception) { AppLogger.w(TAG, "could not open settings: ${e.message}"); false }
        }
    }
}

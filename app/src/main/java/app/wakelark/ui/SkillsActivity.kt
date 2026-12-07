package app.wakelark.ui

import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.card.MaterialCardView
import app.wakelark.R
import app.wakelark.api.Profiles
import app.wakelark.settings.SettingsManager
import kotlinx.coroutines.launch

/**
 * Skills: the server's profiles (api/Profiles, `GET /v1/profiles`). A tap makes one active and returns to the chat, where the
 * header shows its name and the next turn carries it as `metadata.profile`; a tap on the active one clears it. Built in code
 * like the Alerts screen.
 */
class SkillsActivity : AppCompatActivity() {
    private val navDrawer by lazy { NavDrawer(this, R.id.nav_skills) }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        navDrawer.watch(ev)
        return super.dispatchTouchEvent(ev)
    }

    private lateinit var list: LinearLayout
    private lateinit var note: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(16)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        note = text(getString(R.string.skills_note), 14f, secondary = true).apply { setPadding(0, 0, 0, dp(12)) }
        root.addView(note)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        setContentView(ScrollView(this).apply { addView(root) })
        navDrawer.install(getString(R.string.skills_title))
    }

    override fun onResume() {
        super.onResume()
        navDrawer.refresh()
        show(Profiles.cached)
        val s = SettingsManager.getInstance(this)
        lifecycleScope.launch { show(Profiles.refresh(s.getServerUrl(), s.getApiToken(), force = true)) }
    }

    private fun show(profiles: List<Profiles.Profile>) {
        note.text = getString(if (profiles.isEmpty()) R.string.skills_empty else R.string.skills_note)
        list.removeAllViews()
        val active = Profiles.active.value
        profiles.forEach { list.addView(card(it, it.name == active)) }
    }

    private fun card(p: Profiles.Profile, on: Boolean): MaterialCardView {
        val card = MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
            radius = dp(12).toFloat()
            cardElevation = 0f
            strokeWidth = dp(if (on) 2 else 1)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                Profiles.select(if (on) null else p.name)
                startActivity(Intent(this@SkillsActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                finish()
            }
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; minimumHeight = dp(72); setPadding(dp(16), dp(12), dp(16), dp(12)) }
        col.addView(text(p.name, 17f, bold = true))
        if (p.description.isNotEmpty()) col.addView(text(p.description, 15f, secondary = true))
        val meta = listOfNotNull(p.model.takeIf { it.isNotEmpty() }, getString(R.string.skills_active).takeIf { on }).joinToString(", ")
        if (meta.isNotEmpty()) col.addView(text(meta, 13f, secondary = true))
        card.addView(col)
        return card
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

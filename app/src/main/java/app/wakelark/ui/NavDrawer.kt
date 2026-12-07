package app.wakelark.ui

import android.content.Intent
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.annotation.IdRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.drawerlayout.widget.DrawerLayout
import app.wakelark.R
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger
import com.google.android.material.button.MaterialButton
import com.google.android.material.navigation.NavigationView

/**
 * The side drawer (v66, the approved mockup of 2026-11-17): every screen in one list, Settings and Help under a divider,
 * New session as a button at the foot. Every top-level screen has its menu button at the top left (v67: Settings had a
 * back arrow and the camera an X at the top right). Opened by the menu button, or on Chat, Alerts and Alarms and timers
 * also by a swipe right anywhere ([SwipeWatcher]; Settings has sliders and the camera its own gestures); a swipe left,
 * a tap on the dimmed screen or Back closes it. It wraps the activity's
 * content after setContentView, so the screens keep their own layouts. [here] is the screen's item, shown checked.
 */
class NavDrawer(
    private val activity: AppCompatActivity, @IdRes private val here: Int, private val onNewSession: (() -> Unit)? = null,
    /** Touches that start where a sideways drag means something else (the chat's input field) are not swipes. */
    ignore: (MotionEvent) -> Boolean = { false },
) {
    private lateinit var drawer: DrawerLayout
    private lateinit var nav: NavigationView
    private var alertsBadge: TextView? = null
    private val swipe = SwipeWatcher(activity, ignore) { go -> if (go == ChatSwipe.Go.RIGHT) open() else close() }

    /**
     * [title]: the screen has no header of its own (its theme has no action bar), so one is added above it with the
     * title and the menu button. Chat, Settings and the camera have their own and pass null.
     */
    fun install(title: String? = null) {
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        var page = content.getChildAt(0)
        content.removeView(page)
        if (title != null) {
            val bar = com.google.android.material.appbar.MaterialToolbar(activity).apply {
                this.title = title
                setNavigationIcon(R.drawable.ic_menu_lines)
                setNavigationContentDescription(R.string.nav_open)
                setNavigationOnClickListener { open() }
            }
            page = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(page, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            }
        }
        drawer = DrawerLayout(activity)
        drawer.addView(page, DrawerLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        nav = NavigationView(activity).apply {
            layoutParams = DrawerLayout.LayoutParams(dp(312), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START)
            inflateMenu(R.menu.menu_drawer)
            addHeaderView(header())
            setCheckedItem(here)
            setNavigationItemSelectedListener { item -> drawer.closeDrawer(GravityCompat.START); go(item.itemId); true }
            // The current screen in the app's own accent; Material's default secondary colour is a green that clashed (v68 audit).
            val accent = com.google.android.material.color.MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)
            val plain = com.google.android.material.color.MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant)
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            itemTextColor = android.content.res.ColorStateList(states, intArrayOf(accent, plain))
            itemIconTintList = android.content.res.ColorStateList(states, intArrayOf(accent, plain))
            setItemBackgroundResource(R.drawable.bg_nav_item)
        }
        alertsBadge = TextView(activity).apply { textSize = 13f; gravity = Gravity.CENTER_VERTICAL }
        nav.menu.findItem(R.id.nav_alerts)?.actionView = alertsBadge
        nav.menu.findItem(R.id.nav_skills)?.isVisible = false
        nav.menu.findItem(R.id.nav_tasks)?.isVisible = app.wakelark.api.Tasks.available
        nav.addView(MaterialButton(activity).apply {
            setText(R.string.btn_new_session)
            setOnClickListener { askNewSession() }
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56), Gravity.BOTTOM).apply { setMargins(dp(16), 0, dp(16), dp(16)) })
        // The button floats over the list's foot; the list ends above it, so Settings and Help are never hidden under it (QA v0.81, Pixel 2).
        (nav.getChildAt(0) as? ViewGroup)?.apply { clipToPadding = false; setPadding(paddingLeft, paddingTop, paddingRight, dp(88)) }
        drawer.addView(nav)
        content.addView(drawer)
        // Back closes an open drawer before it leaves the screen.
        val back = object : OnBackPressedCallback(false) { override fun handleOnBackPressed() = close() }
        activity.onBackPressedDispatcher.addCallback(activity, back)
        drawer.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerOpened(v: android.view.View) { back.isEnabled = true }
            override fun onDrawerClosed(v: android.view.View) { back.isEnabled = false }
        })
    }

    /** Pass every touch from the activity's dispatchTouchEvent. */
    fun watch(ev: MotionEvent) = swipe.watch(ev)

    fun open() { if (::drawer.isInitialized) { refresh(); showSkills(); drawer.openDrawer(GravityCompat.START) } }

    /** Skills is in the list only when the server offers profiles (api/Profiles): hidden when the list is empty or the call fails. */
    private fun showSkills() {
        fun apply() { nav.menu.findItem(R.id.nav_skills)?.isVisible = app.wakelark.api.Profiles.cached.isNotEmpty() }
        apply()
        val s = SettingsManager.getInstance(activity)
        activity.lifecycleScope.launch { app.wakelark.api.Profiles.refresh(s.getServerUrl(), s.getApiToken()); apply() }
        // Tasks is in the list only while the server says its task source is set up (api/Tasks); a server without the route hides it.
        nav.menu.findItem(R.id.nav_tasks)?.isVisible = app.wakelark.api.Tasks.available
        activity.lifecycleScope.launch {
            app.wakelark.api.Tasks.load(s.getServerUrl(), s.getApiToken())
            nav.menu.findItem(R.id.nav_tasks)?.isVisible = app.wakelark.api.Tasks.available
        }
    }
    fun close() { if (::drawer.isInitialized) drawer.closeDrawer(GravityCompat.START) }

    /** The count of alerts that came since the Alerts screen was last opened. Call from onResume. */
    fun refresh() {
        val n = unseenAlerts(activity)
        alertsBadge?.text = if (n > 0) n.toString() else ""
        if (::nav.isInitialized) nav.setCheckedItem(here)
    }

    private fun header() = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(28), dp(28), dp(16), dp(16))
        addView(TextView(activity).apply { setText(R.string.app_name); textSize = 24f; typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) })
        addView(TextView(activity).apply { text = app.wakelark.util.BuildInfo.LABEL; textSize = 13f })
    }

    private fun go(@IdRes id: Int) {
        if (id == here) return
        val main = activity is MainActivity
        AppLogger.i(TAG, "Drawer: ${activity.resources.getResourceEntryName(id)} from ${activity.javaClass.simpleName}")
        if (id == R.id.nav_chat) {
            activity.startActivity(Intent(activity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } else {
            val screen: Class<*> = when (id) {
                R.id.nav_alerts -> app.wakelark.alerts.AlertsActivity::class.java
                R.id.nav_timers -> AlarmsTimersActivity::class.java
                R.id.nav_skills -> SkillsActivity::class.java
                R.id.nav_tasks -> TasksActivity::class.java
                R.id.nav_camera -> app.wakelark.camera.CameraActivity::class.java
                R.id.nav_settings -> app.wakelark.settings.SettingsActivity::class.java
                R.id.nav_help -> HelpActivity::class.java
                else -> return
            }
            activity.startActivity(Intent(activity, screen))
            // One screen above the chat at a time: the one being left goes, so Back always lands on the chat.
            if (!main) activity.finish()
        }
        @Suppress("DEPRECATION") activity.overridePendingTransition(0, 0)
    }

    /** It clears the chat on screen, so it asks first (on the drive he held off testing it to keep the chat). */
    private fun askNewSession() {
        AlertDialog.Builder(activity)
            .setMessage(R.string.nav_new_session_ask)
            .setPositiveButton(R.string.nav_new_session_yes) { _, _ ->
                close()
                onNewSession?.invoke() ?: run {
                    SettingsManager.getInstance(activity).clearSessionForNewConversation()
                    ChatHistoryManager(activity).clear()
                    go(R.id.nav_chat)
                }
            }
            .setNegativeButton(R.string.nav_cancel, null)
            .show()
    }

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "NavDrawer"
        private const val PREFS = "nav_drawer"
        private const val ALERTS_SEEN = "alerts_seen_s"

        /** The Alerts screen calls this when it is shown. */
        fun alertsSeen(c: android.content.Context) =
            c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit().putLong(ALERTS_SEEN, System.currentTimeMillis() / 1000).apply()

        fun unseenAlerts(c: android.content.Context): Int {
            val seen = c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).getLong(ALERTS_SEEN, 0L)
            return app.wakelark.alerts.AlertCenter.kept(c).count { it.ts > seen }
        }
    }
}

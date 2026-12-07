package app.wakelark.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Source guards for the side drawer (v66): every screen is in it, and the three screens that carry it install it. */
class NavDrawerTest {
    private fun src(path: String) = File("src/main/$path").readText()

    @Test fun theDrawerListsEveryScreen() {
        val menu = src("res/menu/menu_drawer.xml")
        for (id in listOf("nav_chat", "nav_alerts", "nav_timers", "nav_camera", "nav_skills", "nav_settings", "nav_help")) assertTrue(id, menu.contains("@+id/$id"))
    }

    @Test fun chatAlertsAndTimersCarryIt() {
        for ((f, id) in listOf("java/app/wakelark/ui/MainActivity.kt" to "nav_chat", "java/app/wakelark/alerts/AlertsActivity.kt" to "nav_alerts",
                "java/app/wakelark/ui/AlarmsTimersActivity.kt" to "nav_timers")) {
            val s = src(f)
            assertTrue(f, s.contains("R.id.$id") && s.contains("navDrawer.install(") && s.contains("navDrawer.watch(ev)"))
        }
    }

    @Test fun newSessionAsksFirst() {
        assertTrue(src("java/app/wakelark/ui/NavDrawer.kt").contains("setMessage(R.string.nav_new_session_ask)"))
    }

    @Test fun everyTopLevelScreenHasTheMenuButtonTopLeft() {
        // v67: Settings had a back arrow and the camera an X at the top right.
        for ((f, id) in listOf("java/app/wakelark/settings/SettingsActivity.kt" to "nav_settings", "java/app/wakelark/ui/HelpActivity.kt" to "nav_help",
                "java/app/wakelark/camera/CameraActivity.kt" to "nav_camera")) {
            val s = src(f)
            assertTrue(f, s.contains("NavDrawer(this, R.id.$id)") && s.contains("navDrawer.install("))
        }
        assertTrue(src("res/layout/activity_settings.xml").contains("app:navigationIcon=\"@drawable/ic_menu_lines\""))
        val cam = src("res/layout/activity_camera.xml")
        assertTrue(cam.contains("@+id/btnCameraMenu") && !cam.contains("btnCameraClose"))
        for (f in listOf("java/app/wakelark/ui/HelpActivity.kt", "java/app/wakelark/alerts/AlertsActivity.kt", "java/app/wakelark/ui/AlarmsTimersActivity.kt")) {
            // These themes have no action bar: the drawer adds the header with the menu button (v67).
            assertTrue(f, src(f).contains("navDrawer.install(getString(R.string."))
        }
    }
}

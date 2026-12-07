package app.wakelark.alarms

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v58: an own alarm must ring like a clock alarm. These guard the pieces that cannot run on the JVM: the scheduling call,
 * the restore points after a reboot and an update, and the ring notification's buttons.
 */
class AlarmRingingSourceGuardTest {
    private fun src(path: String) = File("src/main/java/app/wakelark/$path").readText()
    private val manifest = File("src/main/AndroidManifest.xml").readText()

    @Test fun anAlarmIsAnAlarmClockSoItSurvivesDozeAndShowsAsTheNextAlarm() {
        val tm = src("timers/TimerManager.kt")
        assertTrue(tm.contains("if (t.alarm) {") && tm.contains("am.setAlarmClock(AlarmManager.AlarmClockInfo(t.endsAt"))
        assertTrue(manifest.contains("android.permission.USE_EXACT_ALARM"))
    }

    @Test fun aRebootAndAnAppUpdateRescheduleEveryAlarm() {
        assertTrue(manifest.contains("android.intent.action.BOOT_COMPLETED"))
        assertTrue(manifest.contains("android.intent.action.MY_PACKAGE_REPLACED"))
        assertTrue(manifest.contains("RECEIVE_BOOT_COMPLETED"))
        val vs = src("service/BootReceiver.kt")
        assertTrue("BootReceiver missing", vs.contains("class BootReceiver") && vs.contains("Boot completed"))
        val boot = vs.substringAfter("class BootReceiver", "").substringBefore("Boot completed", "")
        assertTrue(boot.contains("ACTION_MY_PACKAGE_REPLACED") && boot.contains("TimerManager.rescheduleAll(context)"))
        assertTrue(src("WakelarkApp.kt").contains("TimerManager.rescheduleAll(this)"))
    }

    @Test fun theRingNotificationHasStopAndSnoozeAndWakesTheScreen() {
        val tm = src("timers/TimerManager.kt")
        assertTrue(tm.contains("\"Stop\" else \"Dismiss\"") && tm.contains("\"Snooze\""))
        // v61: the full-screen intent opens the ringing screen, and the app plays the ring itself until Stop or Snooze.
        assertTrue(tm.contains("setFullScreenIntent(ringScreen(context, t), true)"))
        assertTrue(manifest.contains(".alarms.AlarmRingActivity") && manifest.contains("android:showWhenLocked=\"true\""))
        assertTrue(tm.contains("AlarmRinger.start(context, t.id)") && tm.contains("AlarmRinger.stop(id)"))
        val ringer = src("alarms/AlarmRinger.kt")
        assertTrue(ringer.contains("USAGE_ALARM") && ringer.contains("isLooping = true"))
        val ring = src("alarms/AlarmRingActivity.kt")
        assertTrue(ring.contains("TimerManager.ACTION_SNOOZE") && ring.contains("TimerManager.ACTION_DISMISS"))
        assertTrue(manifest.contains("android.permission.USE_FULL_SCREEN_INTENT"))
        assertTrue(tm.contains("ACTION_SNOOZE -> {"))
    }

    @Test fun theClockAppIsNoLongerUsed() {
        assertFalse(manifest.contains("SET_ALARM") || manifest.contains("DISMISS_ALARM"))
        for (f in listOf("alarms/AlarmRunner.kt", "alarms/ClockSync.kt", "alarms/AlarmReply.kt")) {
            val s = src(f)
            assertFalse(f, s.contains("AlarmClock.ACTION") || s.contains("ACTION_SET_ALARM") || s.contains("ACTION_DISMISS_ALARM"))
        }
    }

    @Test fun theScreenAndItsDrawerItemAreWired() {
        // v66: the header button moved into the side drawer (ui/NavDrawer.kt).
        assertTrue(manifest.contains(".ui.AlarmsTimersActivity"))
        assertTrue(File("src/main/res/menu/menu_drawer.xml").readText().contains("@+id/nav_timers"))
        assertTrue(src("ui/NavDrawer.kt").contains("R.id.nav_timers -> AlarmsTimersActivity::class.java"))
        for (d in listOf("ic_alarm_clock", "ic_hourglass", "ic_stopwatch", "ic_bell", "ic_trash", "ic_stop_square")) {
            val xml = File("src/main/res/drawable/$d.xml").readText()
            assertTrue(d, xml.contains("colorControlNormal"))   // tinted from the theme: reads in light and dark
        }
    }
}

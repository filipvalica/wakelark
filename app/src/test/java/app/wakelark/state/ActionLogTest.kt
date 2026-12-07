package app.wakelark.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ActionLogTest {
    @Before fun reset() = ActionLog.clear()

    @Test
    fun keepsOnlyTheLastTenNewestLast() {
        repeat(15) { ActionLog.start("user", "photo", "take $it", 1_000L * it) }
        val r = ActionLog.recent()
        assertEquals(ActionLog.MAX, r.size)
        assertEquals("take 5", r.first().text)
        assertEquals("take 14", r.last().text)
    }

    @Test
    fun recordsWhoAskedAndCapsTheWords() {
        ActionLog.start("assistant", "screenshot", "  take a   screenshot " + "x".repeat(200))
        val a = ActionLog.recent().single()
        assertEquals("assistant", a.by)
        assertEquals(ActionLog.MAX_TEXT, a.text.length)
        assertTrue(a.text.startsWith("take a screenshot x"))
        assertNull(a.ok)
    }

    @Test
    fun outcomeGoesToTheNewestOpenActionOfThatKind() {
        ActionLog.start("user", "photo", "one")
        ActionLog.start("user", "screenshot", "two")
        assertTrue(ActionLog.finish("photo", false))
        assertFalse("already has an outcome", ActionLog.finish("photo", true))
        assertFalse("nothing of that kind", ActionLog.finish("alarm", true))
        assertEquals(listOf<Boolean?>(false, null), ActionLog.recent().map { it.ok })
    }

    @Test
    fun theStateCarriesActionsOnlyWhileTheSettingIsOn() {
        ActionLog.start("user", "media", "play music")
        assertEquals(1, ActionLog.forState(true).size)
        assertTrue(ActionLog.forState(false).isEmpty())
    }

    @Test
    fun aDirectiveThatIsNotAClaimedCommandGetsItsOutcome() {
        ActionLog.start("assistant", "set_setting", "set speech speed to 1.2")
        assertTrue(ActionLog.finish("set_setting", true))
        assertEquals(true, ActionLog.recent().single().ok)
    }

    /** Row 915: a tap by hand, or another app's alarm, reaches the assistant as done; the Clock app line once per change. */
    @Test
    fun handActionsAndAnotherAppsAlarmAreLoggedAsDone() {
        ActionLog.done("ui", "delete_alarm", "Wake up")
        ActionLog.otherAppAlarm("Tue 07:00")
        ActionLog.otherAppAlarm("Tue 07:00")
        ActionLog.otherAppAlarm(null)
        val r = ActionLog.recent()
        assertEquals(listOf("ui", "system", "system"), r.map { it.by })
        assertEquals(listOf("Wake up", "Tue 07:00", "none"), r.map { it.text })
        assertTrue(r.all { it.ok == true })
    }
}

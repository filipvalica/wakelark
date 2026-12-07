package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectiveLogTest {
    private fun newLog(out: MutableList<String>) = DirectiveResult { out += it }

    @Test fun exactFormat() {
        val out = mutableListOf<String>()
        val d = newLog(out)
        d.begin("alarms")
        d.finish("Alarm set for 6 AM.")
        assertEquals(listOf("result kind=alarms ok=true said=\"Alarm set for 6 AM.\""), out)
    }

    @Test fun oneLinePerResult() {
        val out = mutableListOf<String>()
        val d = newLog(out)
        d.begin("navigation")
        d.finish("Navigating to the library.")
        d.finish("I couldn't open Maps.")
        assertEquals(1, out.size)
    }

    @Test fun finishWithNothingOpenIsSilent() {
        val out = mutableListOf<String>()
        newLog(out).finish("Okay.")
        assertTrue(out.isEmpty())
    }

    @Test fun anUnfinishedResultIsClosedByTheNextBegin() {
        val out = mutableListOf<String>()
        val d = newLog(out)
        d.begin("volume")
        d.begin("alarms")
        assertEquals(listOf("result kind=volume ok=false said=\"\""), out)
        assertEquals("alarms", d.pending())
    }

    @Test fun expireLogsNotOk() {
        val out = mutableListOf<String>()
        val d = newLog(out)
        d.begin("play")
        d.expire()
        assertEquals(listOf("result kind=play ok=false said=\"\""), out)
        assertNull(d.pending())
    }

    @Test fun cancelLogsNothing() {
        val out = mutableListOf<String>()
        val d = newLog(out)
        d.begin("open_app")
        d.cancel()
        d.finish("x")
        assertTrue(out.isEmpty())
    }

    @Test fun quotesAndNewlinesAreCleanedAndCapped() {
        val l = DirectiveResult.line("k", true, "He said \"hi\"\nthere " + "x".repeat(400))
        assertTrue(l.startsWith("result kind=k ok=true said=\"He said 'hi' there x"))
        assertTrue(l.length < 220)
        assertFalse(l.contains('\n'))
    }

    @Test fun okTable() {
        for (s in listOf("Alarm set for 6 AM.", "Okay.", "Volume 5.", "No alarm is set.", "Your next alarm is at 7 AM tomorrow.")) assertTrue(s, DirectiveResult.okOf(s))
        for (s in listOf("I couldn't open Maps.", "I can't do that on the phone yet.", "Open the Clock app to turn off your 7 AM alarm.", "Spotify isn't installed on this phone.",
            "Chess isn't on your list of apps the assistant can open. You can add it in Settings.", "I can only see your next alarm, at 4 PM.")) assertFalse(s, DirectiveResult.okOf(s))
    }

    @Test fun fallbackLineIsAPlainSentence() {
        assertEquals("I can't do that on the phone yet.", DirectiveResult.NO_HANDLER_LINE)
        assertFalse(DirectiveResult.okOf(DirectiveResult.NO_HANDLER_LINE))
    }

    @Test fun aHeldResultIgnoresTheSpokenLineAndIsClosedByTheCheck() {
        // v51 17:02: "kind=play ok=true" was logged 3 s before anything was sent.
        val out = mutableListOf<String>()
        val d = newLog(out)
        d.begin("play")
        d.hold()
        d.finish("Playing Nelly's greatest hits on YouTube Music.")
        assertTrue(out.isEmpty())
        d.release("YouTube Music didn't start playing. Tap play in the app.", ok = false)
        assertEquals(listOf("result kind=play ok=false said=\"YouTube Music didn't start playing. Tap play in the app.\""), out)
        d.release("again", ok = true)
        assertEquals(1, out.size)
    }

    @Test fun holdWithNothingOpenDoesNothingAndExpireStillCloses() {
        val out = mutableListOf<String>()
        val d = newLog(out)
        d.hold()
        d.begin("play")
        d.finish("Playing music.")
        assertEquals(1, out.size)   // the stale hold did not stick to the next result
        d.begin("play"); d.hold(); d.expire()
        assertEquals("result kind=play ok=false said=\"\"", out.last())
    }

    @Test fun screenAccessRefusalIsAFailure() {
        // 2026-11-06 v57 rig: "I need screen access first" logged ok=true with no screenshot taken.
        assertFalse(DirectiveResult.okOf("I need screen access first. Open Wakelark settings, Permissions."))
        assertFalse(DirectiveResult.okOf("Screen access is still off."))
        assertTrue(DirectiveResult.okOf("Screenshot sent."))
    }
}

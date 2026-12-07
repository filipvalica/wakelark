package app.wakelark.wakeword

import app.wakelark.audio.Mic
import app.wakelark.audio.MicWhy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceBookSilentTest {
    private val car = DeviceBook.Connected("Example Car", "Car", true)

    @Test fun theSilentTimeSurvivesSaveAndLoad() {
        val b = DeviceBook(); b.seen(listOf(car), 100L)
        b.update("example-car") { it.copy(silentAtMs = 4_242L) }
        val c = DeviceBook(); c.load(b.dump())
        assertEquals(4_242L, c.get("example-car")!!.silentAtMs)
        assertEquals(b.all(), c.all())
    }

    @Test fun aBookSavedBeforeThisFieldStillLoads() {
        val b = DeviceBook(); b.seen(listOf(car), 100L)
        b.update("example-car") { it.copy(silentAtMs = 4_242L) }
        // 14 fields, as v53 wrote them: the silent time (field 15 of 18) and the three after it are missing
        val old = b.dump().lineSequence().map { l -> if (l.startsWith("example-car")) l.split('|').dropLast(4).joinToString("|") else l }.joinToString("\n")
        val c = DeviceBook(); c.load(old)
        assertNull(c.get("example-car")!!.silentAtMs)
        assertEquals("example-car", c.get("example-car")!!.id)
    }

    @Test fun theSilentFlagMovesTheDecisionToThePhoneMic() {
        val b = DeviceBook(); b.seen(listOf(car), 100L)
        val d = b.get("example-car")!!
        assertEquals(Mic.DEVICE, b.decide(d, listOf(car)).mic)
        val silent = b.decide(d, listOf(car), silent = true)
        assertEquals(Mic.PHONE, silent.mic)
        assertEquals(MicWhy.SILENT, silent.why)
    }
}

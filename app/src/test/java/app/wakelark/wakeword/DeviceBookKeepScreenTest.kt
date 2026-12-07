package app.wakelark.wakeword

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceBookKeepScreenTest {
    private val car = DeviceBook.Connected("Example Car", "Car", true)
    private val buds = DeviceBook.Connected("Example Buds", "Bluetooth", true)

    private fun book(): DeviceBook = DeviceBook().also { it.seen(listOf(car, buds), 100L) }

    @Test fun theSwitchIsOffForANewDevice() {
        assertFalse(book().get("example-car")!!.keepScreenOn)
    }

    @Test fun theSwitchSurvivesSaveAndLoad() {
        val b = book(); b.update("example-car") { it.copy(keepScreenOn = true, silentAtMs = 7L) }
        val c = DeviceBook(); c.load(b.dump())
        assertTrue(c.get("example-car")!!.keepScreenOn)
        assertFalse(c.get("example-buds")!!.keepScreenOn)
        assertEquals(7L, c.get("example-car")!!.silentAtMs)
        assertEquals(b.all(), c.all())
    }

    /** v61 wrote 15 fields a line (no switch), v53 wrote 14 (no silent time either): both load with the switch off and nothing else moved. v63 added a 17th (private) and an 18th (keep listening when charging). */
    @Test fun booksSavedByOlderBuildsLoadWithTheSwitchOff() {
        val b = book(); b.update("example-car") { it.copy(keepScreenOn = true, micGain = 2.5f, offered = true) }
        for (drop in 3..4) {
            val old = b.dump().lineSequence().map { l -> if (l.startsWith("#")) l else l.split('|').dropLast(drop).joinToString("|") }.joinToString("\n")
            val c = DeviceBook(); c.load(old)
            assertEquals(3, c.all().size)
            val d = c.get("example-car")!!
            assertFalse(d.keepScreenOn)
            assertEquals(2.5f, d.micGain, 0.001f)
            assertTrue(d.offered)
        }
    }

    @Test fun onlyAConnectedDeviceWithTheSwitchOnHoldsTheScreen() {
        val b = book()
        assertNull(b.screenHoldDevice(listOf(car, buds)))
        b.update("example-car") { it.copy(keepScreenOn = true) }
        assertEquals("example-car", b.screenHoldDevice(listOf(buds, car))!!.id)
        assertNull(b.screenHoldDevice(listOf(buds)))
        assertNull(b.screenHoldDevice(emptyList()))
    }

    @Test fun phoneAloneNeverHoldsTheScreen() {
        val b = book(); b.update(DeviceBook.PHONE_ID) { it.copy(keepScreenOn = true) }
        assertNull(b.screenHoldDevice(listOf(DeviceBook.Connected("Phone", "Phone", false))))
        assertNull(b.screenHoldDevice(emptyList()))
    }
}

package app.wakelark.wakeword

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Private: read messages aloud here" (v63): on by default, kept across save and load, Phone alone never private. */
class DeviceBookPrivateTest {
    private val car = DeviceBook.Connected("Example Car", "Car", true)
    private val buds = DeviceBook.Connected("Example Buds", "Bluetooth", true)

    private fun book(): DeviceBook = DeviceBook().also { it.seen(listOf(car, buds), 100L) }

    @Test fun aDeviceIsPrivateByDefaultSoAnUpdateChangesNothing() {
        assertTrue(book().get("example-car")!!.privateAudio)
        assertEquals("example-car", book().privateRoute(listOf(car))!!.id)
    }

    @Test fun theMarkSurvivesSaveAndLoad() {
        val b = book(); b.update("example-car") { it.copy(privateAudio = false, keepScreenOn = true) }
        val c = DeviceBook(); c.load(b.dump())
        assertFalse(c.get("example-car")!!.privateAudio)
        assertTrue(c.get("example-car")!!.keepScreenOn)
        assertTrue(c.get("example-buds")!!.privateAudio)
        assertEquals(b.all(), c.all())
    }

    /** A book written by v62 (16 fields a line) loads with every device private, the behaviour of v62, and the charging switch off. */
    @Test fun aV62BookLoadsWithEveryDevicePrivate() {
        val b = book(); b.update("example-car") { it.copy(privateAudio = false, keepScreenOn = true) }
        val old = b.dump().lineSequence().map { l -> if (l.startsWith("#")) l else l.split('|').dropLast(2).joinToString("|") }.joinToString("\n")
        val c = DeviceBook(); c.load(old)
        assertTrue(c.get("example-car")!!.privateAudio)
        assertTrue(c.get("example-car")!!.keepScreenOn)
        assertFalse(c.get("example-car")!!.noSleepCharging)
    }

    @Test fun keepListeningWhenChargingIsOffByDefaultAndSurvivesSaveAndLoad() {
        val b = book()
        assertNull(b.noSleepDevice(listOf(car, buds)))
        b.update("example-car") { it.copy(noSleepCharging = true) }
        val c = DeviceBook(); c.load(b.dump())
        assertTrue(c.get("example-car")!!.noSleepCharging)
        assertEquals("example-car", c.noSleepDevice(listOf(buds, car))!!.id)
        assertNull(c.noSleepDevice(listOf(buds)))
    }

    @Test fun theRouteIsPrivateOnlyWhenTheDeviceSoundGoesToIsMarked() {
        val b = book(); b.update("example-car") { it.copy(privateAudio = false) }
        assertNull(b.privateRoute(listOf(car)))
        assertEquals("example-buds", b.privateRoute(listOf(buds))!!.id)
        assertNull(b.privateRoute(emptyList()))  // the phone's own speaker
        assertNull(b.privateRoute(listOf(DeviceBook.Connected("Never Seen", "Bluetooth", true))))  // no record yet: fail closed
    }
}

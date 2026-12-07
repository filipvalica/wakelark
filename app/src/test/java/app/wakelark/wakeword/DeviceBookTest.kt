package app.wakelark.wakeword

import app.wakelark.audio.Mic
import app.wakelark.audio.MicOverride
import app.wakelark.audio.WakeFilterMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceBookTest {
    private val car = DeviceBook.Connected("Example Car", "Car", hasMic = true)
    private val buds = DeviceBook.Connected("Example Buds", "Bluetooth", hasMic = true)
    private val speaker = DeviceBook.Connected("Desk Speaker", "Bluetooth", hasMic = false)

    @Test fun idsMatchTheOutputPartOfARouteKey() {
        assertEquals("example-car", DeviceBook.idOf("Example Car"))
        assertEquals("headset+example-car", WakeRoute.key(7, "Example Car"))
        assertEquals(listOf("example-car", "example-buds"), DeviceBook.idsFromRouteKeys(listOf("headset+example-car", "phone+example-car+example-buds", "phone")))
    }

    // -- first run: the two retired global settings become every known device's own values --

    @Test fun migrationCopiesTheStoredGainAndFilterToEveryKnownDevice() {
        val b = DeviceBook()
        assertTrue(b.migrate(2.25f, WakeFilterMode.ON, listOf("example-car", "example-buds"), 1_000L))
        for (id in listOf(DeviceBook.PHONE_ID, "example-car", "example-buds")) {
            assertEquals(id, 2.25f, b.get(id)!!.micGain, 0.001f)
            assertEquals(id, WakeFilterMode.ON, b.get(id)!!.filter)
        }
        assertEquals(DeviceBook.PHONE_ID, b.all().first().id)
    }

    @Test fun aDeviceSeenLaterStartsWithTheMigratedValues() {
        val b = DeviceBook()
        b.migrate(3.0f, WakeFilterMode.OFF, emptyList(), 1_000L)
        assertEquals(listOf("example-buds"), b.seen(listOf(buds), 2_000L))
        assertEquals(3.0f, b.get("example-buds")!!.micGain, 0.001f)
        assertEquals(WakeFilterMode.OFF, b.get("example-buds")!!.filter)
    }

    @Test fun migrationRunsOnlyOnce() {
        val b = DeviceBook()
        assertTrue(b.migrate(2.0f, WakeFilterMode.AUTO, emptyList(), 1L))
        assertFalse(b.migrate(5.0f, WakeFilterMode.OFF, emptyList(), 2L))
        assertEquals(2.0f, b.get(DeviceBook.PHONE_ID)!!.micGain, 0.001f)
    }

    @Test fun migratedValuesAreClamped() {
        val b = DeviceBook()
        b.migrate(9f, WakeFilterMode.AUTO, emptyList(), 1L)
        assertEquals(DeviceBook.MAX_GAIN, b.get(DeviceBook.PHONE_ID)!!.micGain, 0.001f)
    }

    // -- the log --

    @Test fun aNewDeviceIsRecordedWithFirstAndLastSeen() {
        val b = DeviceBook()
        assertEquals(listOf("example-car"), b.seen(listOf(car), 1_000L))
        assertTrue(b.seen(listOf(car), 5_000L).isEmpty())
        val d = b.get("example-car")!!
        assertEquals(1_000L, d.firstSeenMs)
        assertEquals(5_000L, d.lastSeenMs)
        assertEquals("Car", d.kind)
        assertFalse(d.calibrated)
    }

    @Test fun phoneAloneIsAlwaysThere() {
        val b = DeviceBook()
        b.seen(emptyList(), 1L)
        assertNotNull(b.get(DeviceBook.PHONE_ID))
    }

    @Test fun theOldestDeviceIsDroppedPastTheLimitButNeverThePhone() {
        val b = DeviceBook()
        for (i in 1..DeviceBook.MAX_DEVICES + 3) b.seen(listOf(DeviceBook.Connected("Dev $i", "Bluetooth", true)), i * 1000L)
        assertEquals(DeviceBook.MAX_DEVICES, b.all().size)
        assertNotNull(b.get(DeviceBook.PHONE_ID))
        assertNull(b.get("dev-1"))
        assertNotNull(b.get("dev-${DeviceBook.MAX_DEVICES + 3}"))
    }

    // -- which record applies, and the mic rule on it --

    @Test fun theConnectedDeviceWithAMicIsTheCurrentOne() {
        val b = DeviceBook(); b.seen(listOf(speaker, buds), 1L)
        assertEquals("example-buds", b.current(listOf(speaker, buds)).id)
        assertEquals("desk-speaker", b.current(listOf(speaker)).id)
        assertEquals(DeviceBook.PHONE_ID, b.current(emptyList()).id)
    }

    @Test fun aConnectedDeviceNotYetInTheBookStillGetsItsOwnRule() {
        val b = DeviceBook()
        val cur = b.current(listOf(car))
        assertEquals("example-car", cur.id)
        assertEquals(Mic.DEVICE, b.decide(cur, listOf(car)).mic)
    }

    @Test fun autoFollowsTheDeviceMicAndTheCalibration() {
        val b = DeviceBook(); b.seen(listOf(car), 1L)
        val c = listOf(car)
        assertEquals(Mic.DEVICE, b.decide(b.get("example-car")!!, c).mic)
        b.update("example-car") { it.copy(calibratedAtMs = 9L, calibratedMic = Mic.PHONE) }
        assertEquals(Mic.PHONE, b.decide(b.get("example-car")!!, c).mic)
        b.update("example-car") { it.copy(override = MicOverride.DEVICE) }
        assertEquals(Mic.DEVICE, b.decide(b.get("example-car")!!, c).mic)
    }

    @Test fun aDeviceWithoutAMicNeverUsesADeviceMic() {
        val b = DeviceBook(); b.seen(listOf(speaker), 1L)
        assertEquals(Mic.PHONE, b.decide(b.get("desk-speaker")!!, listOf(speaker)).mic)
    }

    // -- persistence --

    @Test fun dumpAndLoadRoundTrip() {
        val b = DeviceBook(); b.migrate(2.5f, WakeFilterMode.OFF, emptyList(), 100L)
        b.seen(listOf(car), 200L)
        b.update("example-car") { it.copy(override = MicOverride.PHONE, micUsed = Mic.PHONE, calibratedAtMs = 300L, calibratedMic = Mic.PHONE, micGain = 4f,
            filter = WakeFilterMode.ON, noiseFloorDb = -44f, speechPeakDb = -30.5f, offered = true) }
        val c = DeviceBook(); c.load(b.dump())
        assertEquals(b.all(), c.all())
        assertEquals(2.5f, c.defaultGain, 0.001f)
        assertEquals(WakeFilterMode.OFF, c.defaultFilter)
    }

    @Test fun badLinesAreDropped() {
        val b = DeviceBook()
        b.load("#defaults|2.00|auto\nnot a line\n||||||||||||||\nx|X|k|a|b|auto|-|-|-|1.5|auto|-|-|0\nphone|Phone alone|Phone|1|2|auto|-|-|-|99|zzz|-|-|0")
        assertEquals(1, b.all().size)
        assertEquals(DeviceBook.MAX_GAIN, b.get("phone")!!.micGain, 0.001f)
        assertEquals(WakeFilterMode.AUTO, b.get("phone")!!.filter)
    }

    @Test fun namesCannotBreakTheFormat() {
        val b = DeviceBook(); b.seen(listOf(DeviceBook.Connected("Odd|Name\nwith lines", "Car", true)), 1L)
        val c = DeviceBook(); c.load(b.dump())
        assertEquals(b.all().size, c.all().size)
        assertTrue(c.all().none { it.name.contains('|') || it.name.contains('\n') })
    }

    // -- Reset: the learned gain of one device, both mics --

    @Test fun resetClearsEveryGainLearnedForTheDevice() {
        val g = WakeGainBook()
        g.setProfile(WakeGainBook.Profile("headset+example-car", 12f, -44f, -34f, 1L))
        g.setProfile(WakeGainBook.Profile("phone+example-car", 3f, -60f, -23f, 1L))
        g.setProfile(WakeGainBook.Profile("phone+example-buds", 5f, -60f, -25f, 1L))
        g.setProfile(WakeGainBook.Profile("phone", 1f, -60f, -21f, 1L))
        g.remember("headset+example-car+example-buds", 7f, 100, 5L)
        assertEquals(12f, g.learnedDb("headset+example-car")!!, 0.001f)
        assertEquals(3, g.clearDevice("example-car"))
        assertNull(g.learnedDb("headset+example-car"))
        assertNull(g.learnedDb("phone+example-car"))
        assertNotNull(g.learnedDb("phone+example-buds"))
        assertNotNull(g.learnedDb("phone"))
        assertEquals(1, g.clearDevice(DeviceBook.PHONE_ID))
        assertNull(g.learnedDb("phone"))
    }

    @Test fun learnedGainPrefersTheCalibrationThenTheCarriedValue() {
        val g = WakeGainBook()
        assertNull(g.learnedDb("phone"))
        g.remember("phone", 6f, 100, 1L)
        assertEquals(6f, g.learnedDb("phone")!!, 0.001f)
        g.setProfile(WakeGainBook.Profile("phone", 9f, -60f, -29f, 2L))
        assertEquals(9f, g.learnedDb("phone")!!, 0.001f)
    }
}

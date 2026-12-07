package app.wakelark.audio

import app.wakelark.audio.RouteLabel.Dev
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteBadgeTest {
    private val sco = 7
    private val a2dp = 8
    private val wired = 3
    private val speaker = 2

    @Test
    fun labelTable() {
        val cases = listOf(
            Triple(emptyList<Dev>(), false, "Phone"),
            Triple(listOf(Dev(speaker, "Phone")), false, "Phone"),
            Triple(listOf(Dev(a2dp, "Example Buds"), Dev(sco, "Example Buds")), false, "Example Buds"),
            Triple(listOf(Dev(speaker, ""), Dev(a2dp, "Example Car")), true, "Example Car"),
            Triple(listOf(Dev(a2dp, "")), false, "Bluetooth"),
            Triple(listOf(Dev(a2dp, "  ")), true, "Car"),
            Triple(listOf(Dev(wired, "headset")), false, "Wired"),
            Triple(emptyList<Dev>(), true, "Car"),
            Triple(listOf(Dev(wired, ""), Dev(a2dp, "Buds")), false, "Buds"),
        )
        for ((devs, car, want) in cases) assertEquals("$devs car=$car", want, RouteLabel.label(devs, car))
    }

    @Test
    fun longNamesAreShortened() {
        val l = RouteLabel.label(listOf(Dev(a2dp, "A very long earbuds name that does not fit")), false)
        assertEquals(RouteLabel.MAX_CHARS, l.length)
        assertTrue(l.endsWith("…"))
    }

    @Test
    fun firstLabelIsNotAChange() {
        val s = RouteBadgeState()
        assertFalse(s.update("Phone", 0))
        assertFalse(s.flashing(1))
    }

    @Test
    fun changeFlashesForFiveSecondsThenStops() {
        val s = RouteBadgeState()
        s.update("Buds", 0)
        assertFalse("same label again", s.update("Buds", 1_000))
        assertTrue(s.update("Phone", 2_000))
        assertTrue(s.flashing(2_001))
        assertTrue(s.flashing(6_999))
        assertFalse(s.flashing(7_000))
    }

    @Test
    fun aSecondChangeRestartsTheFlash() {
        val s = RouteBadgeState()
        s.update("Buds", 0)
        s.update("Phone", 1_000)
        assertTrue(s.update("Car", 4_000))
        assertTrue(s.flashing(8_999))
        assertFalse(s.flashing(9_000))
    }
}

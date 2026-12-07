package app.wakelark.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadsetRouteTest {
    private val buds = "Alex's earbuds"
    private val car = "car hands-free"

    /** Milliseconds since 20:42:00 on 2026-10-28, the shape of the car-start swap. */
    private fun t(sec: Int, ms: Int) = sec * 1000L + ms

    @Test
    fun carReplacingEarbudsIsReportedOnceAsThePhonesChoice() {
        val tracker = HeadsetSwapTracker()
        // 20:42:18: earbuds removed twice, car added twice (Android repeats SCO events).
        val lines = listOf(
            tracker.onEvent(added = false, name = buds, nowMs = t(18, 889)),
            tracker.onEvent(added = false, name = buds, nowMs = t(18, 934)),
            tracker.onEvent(added = true, name = car, nowMs = t(18, 966)),
            tracker.onEvent(added = true, name = car, nowMs = t(19, 39)),
        ).filterNotNull()
        assertEquals(1, lines.size)
        assertTrue(lines[0].contains("from $buds to $car"))
        assertTrue(lines[0].contains("not the app's choice"))
    }

    @Test
    fun addBeforeRemoveIsAlsoASwap() {
        // 20:46:53: the reverse trip, car removed and earbuds added in the same few ms.
        val tracker = HeadsetSwapTracker()
        assertNull(tracker.onEvent(added = true, name = buds, nowMs = t(53, 254)))
        val line = tracker.onEvent(added = false, name = car, nowMs = t(53, 258))
        assertTrue(line!!.contains("from $car to $buds"))
    }

    @Test
    fun loneRemovalIsNotASwap() {
        // 20:56:42: earbuds put away, nothing replaced them.
        val tracker = HeadsetSwapTracker()
        assertNull(tracker.onEvent(added = false, name = buds, nowMs = 0))
        assertNull(tracker.onEvent(added = false, name = buds, nowMs = 26))
    }

    @Test
    fun sameDeviceComingBackIsNotASwap() {
        // Removed 20:56:42, back 21:00:52: a reconnect, and the same device anyway.
        val tracker = HeadsetSwapTracker()
        assertNull(tracker.onEvent(added = false, name = buds, nowMs = 0))
        assertNull(tracker.onEvent(added = true, name = buds, nowMs = 250_000))
        assertNull(tracker.onEvent(added = true, name = buds, nowMs = 250_100))
    }

    @Test
    fun sameDeviceFlappingQuicklyIsNotASwap() {
        // A link that drops and comes straight back is a reconnect, not a route change.
        val tracker = HeadsetSwapTracker()
        assertNull(tracker.onEvent(added = false, name = buds, nowMs = 0))
        assertNull(tracker.onEvent(added = true, name = buds, nowMs = 400))
        assertNull(tracker.onEvent(added = false, name = buds, nowMs = 800))
    }

    @Test
    fun differentDeviceLongAfterARemovalIsNotASwap() {
        val tracker = HeadsetSwapTracker()
        assertNull(tracker.onEvent(added = false, name = buds, nowMs = 0))
        assertNull(tracker.onEvent(added = true, name = car, nowMs = 60_000))
    }

    @Test
    fun routeLineSaysWhenTheHeadsetWasTheOnlyOne() {
        val line = RouteChoice.explain(listOf(car, car), car)
        assertEquals("conversation route: $car (the only Bluetooth headset the phone has connected)", line)
    }

    @Test
    fun routeLineListsTheAlternativesWhenSeveralAreConnected() {
        val line = RouteChoice.explain(listOf(car, buds), car)
        assertTrue(line.contains("first of 2"))
        assertTrue(line.contains("$car, $buds"))
    }
}

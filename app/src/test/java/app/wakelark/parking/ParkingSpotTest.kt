package app.wakelark.parking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ParkingSpotTest {
    private val spot = ParkingSpot(40.0, -75.0, 8f, 1_000_000L, 271.5f, "content://media/1")

    @Test
    fun encodesAndDecodes() {
        assertEquals(spot, ParkingSpot.decode(spot.encode()))
        val bare = ParkingSpot(-33.5, 151.25, 20f, 5L)
        assertEquals(bare, ParkingSpot.decode(bare.encode()))
        assertNull(ParkingSpot.decode(null))
        assertNull(ParkingSpot.decode(""))
        assertNull(ParkingSpot.decode("1|2"))
        assertNull(ParkingSpot.decode("x|2|3|4"))
        assertNull(ParkingSpot.decode("95|2|3|4||"))
    }

    @Test
    fun distanceAndDirection() {
        // One degree of latitude is about 111.2 km.
        assertEquals(111_195.0, ParkingSpot.distanceM(40.0, -75.0, 41.0, -75.0), 50.0)
        assertEquals(0.0, ParkingSpot.bearingDeg(40.0, -75.0, 41.0, -75.0), 0.01)
        assertEquals(90.0, ParkingSpot.bearingDeg(0.0, 0.0, 0.0, 1.0), 0.01)
        assertEquals("north", ParkingSpot.compass(0.0))
        assertEquals("north", ParkingSpot.compass(359.0))
        assertEquals("northeast", ParkingSpot.compass(40.0))
        assertEquals("east", ParkingSpot.compass(90.0))
        assertEquals("southwest", ParkingSpot.compass(225.0))
        assertEquals("northwest", ParkingSpot.compass(-45.0))
    }

    @Test
    fun spokenDistances() {
        assertEquals("about 80 meters", ParkingSpot.spokenDistance(81.0, feet = false))
        assertEquals("about 320 meters", ParkingSpot.spokenDistance(318.0, feet = false))
        assertEquals("about 1.2 kilometers", ParkingSpot.spokenDistance(1234.0, feet = false))
        assertEquals("about 5 meters", ParkingSpot.spokenDistance(1.0, feet = false))
        assertEquals("about 100 feet", ParkingSpot.spokenDistance(30.0, feet = true))
        assertEquals("about 2 miles", ParkingSpot.spokenDistance(3219.0, feet = true))
        assertTrue(ParkingSpot.usesFeet(Locale.US))
        assertTrue(!ParkingSpot.usesFeet(Locale.UK))
    }

    @Test
    fun howLongAgo() {
        assertEquals("just now", ParkingSpot.ago(20_000))
        assertEquals("a minute ago", ParkingSpot.ago(61_000))
        assertEquals("12 minutes ago", ParkingSpot.ago(12 * 60_000L))
        assertEquals("an hour ago", ParkingSpot.ago(80 * 60_000L))
        assertEquals("3 hours ago", ParkingSpot.ago(3 * 3_600_000L + 5))
        assertEquals("yesterday", ParkingSpot.ago(30 * 3_600_000L))
        assertEquals("4 days ago", ParkingSpot.ago(4 * 86_400_000L))
        assertEquals("just now", ParkingSpot.ago(-5))
    }

    @Test
    fun describesTheWayBack() {
        val now = spot.savedAtMs + 25 * 60_000L
        // 0.003 degrees south of the car is about 330 m, so the car is north.
        assertEquals("Your car is about 330 meters north. You parked 25 minutes ago.", spot.describe(Triple(39.997, -75.0, 5f), now, feet = false))
        // Inside the two fixes' error: no direction.
        assertEquals("Your car is right around here. You parked 25 minutes ago.", spot.describe(Triple(40.0001, -75.0, 10f), now, feet = false))
        assertEquals("You parked 25 minutes ago. I couldn't get your location just now.", spot.describe(null, now, feet = false))
    }

    @Test
    fun anUnknownAccuracyIsKeptUnknown() {
        val noAcc = ParkingSpot(40.0, -75.0, null, 7L)
        assertEquals(noAcc, ParkingSpot.decode(noAcc.encode()))
        // Not 0: that would be spoken as "to within about 5 meters".
        assertEquals("Saved where you parked.", ParkingSpot.savedLine(null, 0L, feet = false))
        assertEquals("Saved where you parked to within about 10 meters.", ParkingSpot.savedLine(8f, 0L, feet = false))
        assertEquals("Saved where you parked to within about 30 feet.", ParkingSpot.savedLine(8f, 30_000L, feet = true))
    }

    @Test
    fun anOldFallbackFixSaysHowOldItIs() {
        assertEquals("Saved where you parked, using a location from 2 minutes ago.", ParkingSpot.savedLine(null, 125_000L, feet = false))
        assertEquals("Saved where you parked to within about 40 meters, using a location from a minute ago.", ParkingSpot.savedLine(40f, 70_000L, feet = false))
    }

    @Test
    fun describingWithoutAccuracyDoesNotInventOne() {
        val unknown = ParkingSpot(40.0, -75.0, null, 1_000_000L)
        val now = 1_000_000L + 60_000L
        // 0.0001 degrees is about 11 m: inside the assumed error on both sides, so no direction.
        assertEquals("Your car is right around here. You parked a minute ago.", unknown.describe(Triple(39.9999, -75.0, null), now, feet = false))
    }
}

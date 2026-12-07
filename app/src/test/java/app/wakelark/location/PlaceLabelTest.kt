package app.wakelark.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceLabelTest {
    @Test fun townInsideCityWins() = assertEquals("Springfield Heights, Illinois",
        PlaceLabel.of("Springfield Heights", "Springfield", "Sangamon County", "Illinois", "62701"))

    @Test fun cityWhenNoSuburb() = assertEquals("Springfield, Illinois",
        PlaceLabel.of(null, "Springfield", "Sangamon County", "Illinois", "62701"))

    @Test fun countyWhenNoTown() = assertEquals("Sangamon County, Illinois",
        PlaceLabel.of("", " ", "Sangamon County", "Illinois", null))

    @Test fun zipSearchKeepsTheZip() = assertEquals("Springfield, Illinois 62701",
        PlaceLabel.of(null, "Springfield", null, "Illinois", "62701", "62701"))

    @Test fun placeSearchAddsNoZip() = assertEquals("Springfield, Illinois",
        PlaceLabel.of(null, "Springfield", null, "Illinois", "62701", "springfield"))

    @Test fun nothingKnownIsBlank() = assertEquals("", PlaceLabel.of(null, null, null, null, null))

    @Test fun zipShapes() {
        assertTrue(PlaceLabel.isZip(" 62701 "))
        assertTrue(PlaceLabel.isZip("62701-1234"))
        assertFalse(PlaceLabel.isZip("6270"))
        assertFalse(PlaceLabel.isZip("Springfield"))
    }
}

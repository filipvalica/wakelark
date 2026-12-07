package app.wakelark.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PickerStartTest {
    private val saved = FixedPlace(29.76, -95.37, "Home base")

    @Test
    fun theSavedPlaceWins() {
        val s = PickerStart.of(saved, 40.0, -74.0)
        assertEquals(PickerStart.Source.SAVED, s.source)
        assertEquals(29.76, s.lat, 0.0)
        assertEquals("Home base", s.label)
    }

    @Test
    fun withoutASavedPlaceTheCurrentFixIsTheStart() {
        val s = PickerStart.of(null, 40.69, -74.04)
        assertEquals(PickerStart.Source.FIX, s.source)
        assertEquals(40.69, s.lat, 0.0)
        assertEquals(14, s.zoom)
    }

    @Test
    fun withNeitherTheMapCentreIsTheStartNeverZeroZero() {
        for (fix in listOf(null to null, 0.0 to 0.0, 0.001 to -0.002, 95.0 to 10.0, Double.NaN to 3.0)) {
            val s = PickerStart.of(null, fix.first, fix.second)
            assertEquals(PickerStart.Source.MAP_CENTRE, s.source)
            assertEquals(PickerStart.CENTRE_LAT, s.lat, 0.0)
            assertTrue(s.zoom == PickerStart.CENTRE_ZOOM)
        }
    }

    @Test
    fun aSavedPlaceAtZeroZeroIsNotTrusted() {
        val s = PickerStart.of(FixedPlace(0.0, 0.0, "Fixed place"), 40.0, -74.0)
        assertEquals(PickerStart.Source.FIX, s.source)
    }

    @Test
    fun zeroZeroCannotBeSavedAsAPlace() {
        assertNull(FixedPlace.of(0.0, 0.0, "x"))
        assertEquals(FixedPlace(0.5, 0.5, "x"), FixedPlace.of(0.5, 0.5, "x"))
        assertEquals(FixedPlace(-77.85, 166.67, "Antarctica"), FixedPlace.of(-77.85, 166.67, "Antarctica"))
    }

    @Test
    fun theQueryCarriesStartZoomAndLabel() {
        assertEquals("?lat=29.76&lon=-95.37&zoom=13&label=Home+base", PickerStart.of(saved, null, null).query())
    }
}

package app.wakelark.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocationHeaderTest {
    private val now = 1_000_000L
    private fun s(lat: Double = 40.69, lon: Double = -74.04, acc: Float? = 15f, ageMs: Long = 20_000, hdg: Float? = null, spd: Float? = null) =
        LocationHeader.Sample(lat, lon, acc, now - ageMs, hdg, spd)

    @Test
    fun formatsTheDocumentedShape() {
        assertEquals("40.69000,-74.04000;acc=15;age=20", LocationHeader.format(s(), now))
        assertEquals("40.69000,-74.04000;acc=15;age=20;hdg=270;spd=12.5", LocationHeader.format(s(hdg = 270f, spd = 12.5f), now))
    }

    @Test
    fun usesADotAndNeverTheLocalesComma() {
        val before = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.GERMANY)
        try { assertEquals("40.69000,-74.04000;acc=15;age=20;spd=3.0", LocationHeader.format(s(spd = 3f), now)) }
        finally { java.util.Locale.setDefault(before) }
    }

    @Test
    fun oldOrMissingFixesGiveNoHeader() {
        assertNull(LocationHeader.format(null, now))
        assertNull(LocationHeader.format(s(ageMs = LocationHeader.MAX_AGE_MS + 1), now))
        assertEquals("40.69000,-74.04000;acc=15;age=120", LocationHeader.format(s(ageMs = LocationHeader.MAX_AGE_MS), now))
        assertNull(LocationHeader.format(s(ageMs = -5), now))
    }

    @Test
    fun invalidNumbersGiveNoHeader() {
        val bad = listOf(s(lat = 91.0), s(lat = -90.1), s(lon = 180.5), s(lon = Double.NaN), s(lat = Double.POSITIVE_INFINITY))
        for (b in bad) assertNull(b.toString(), LocationHeader.format(b, now))
    }

    @Test
    fun optionalPartsAreLeftOutWhenUnknownOrAbsurd() {
        assertEquals("40.69000,-74.04000;age=20", LocationHeader.format(s(acc = null), now))
        assertEquals("40.69000,-74.04000;age=20", LocationHeader.format(s(acc = 0f), now))
        assertEquals("40.69000,-74.04000;age=20", LocationHeader.format(s(acc = Float.NaN), now))
        assertEquals("40.69000,-74.04000;acc=15;age=20", LocationHeader.format(s(hdg = 400f, spd = -1f), now))
        assertEquals("40.69000,-74.04000;acc=15;age=20", LocationHeader.format(s(hdg = Float.NaN, spd = 500f), now))
    }

    @Test
    fun freshnessMatchesTheHeader() {
        assertEquals(true, LocationHeader.isFresh(s(), now))
        assertEquals(false, LocationHeader.isFresh(null, now))
        assertEquals(false, LocationHeader.isFresh(s(ageMs = LocationHeader.MAX_AGE_MS + 1), now))
        assertEquals(false, LocationHeader.isFresh(s(lat = 99.0), now))
    }

    @Test
    fun headerNameIsStable() = assertEquals("x-location", LocationHeader.HEADER)

    @Test
    fun sendAndAskKeepAFixInTheBackgroundOnlyWithPermission() {
        assertEquals(true, LocationMode.refreshesInBackground(LocationMode.SEND, true))
        assertEquals(true, LocationMode.refreshesInBackground(LocationMode.ASK, true))
        assertEquals(false, LocationMode.refreshesInBackground(LocationMode.SEND, false))
        assertEquals(false, LocationMode.refreshesInBackground(LocationMode.NONE, true))
        assertEquals(false, LocationMode.refreshesInBackground(LocationMode.FIXED, true))
    }
}

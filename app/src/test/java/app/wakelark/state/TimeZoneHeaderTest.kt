package app.wakelark.state

import org.junit.Assert.assertEquals
import org.junit.Test

class TimeZoneHeaderTest {
    @Test
    fun zoneIdsPassThrough() {
        assertEquals("America/Chicago", TimeZoneHeader.clean("America/Chicago"))
        assertEquals("Europe/Oslo", TimeZoneHeader.clean(" Europe/Oslo "))
        assertEquals("UTC", TimeZoneHeader.clean("UTC"))
        assertEquals("America/Argentina/Buenos_Aires", TimeZoneHeader.clean("America/Argentina/Buenos_Aires"))
        assertEquals("Etc/GMT+5", TimeZoneHeader.clean("Etc/GMT+5"))
    }

    @Test
    fun anythingElseSendsNoHeader() {
        assertEquals(null, TimeZoneHeader.clean(null))
        assertEquals(null, TimeZoneHeader.clean(""))
        assertEquals(null, TimeZoneHeader.clean("Zürich"))
        assertEquals(null, TimeZoneHeader.clean("a b"))
        assertEquals(null, TimeZoneHeader.clean("x".repeat(60)))
    }
}

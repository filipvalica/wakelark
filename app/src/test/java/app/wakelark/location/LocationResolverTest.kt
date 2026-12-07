package app.wakelark.location

import app.wakelark.location.LocationMode.ASK
import app.wakelark.location.LocationMode.FIXED
import app.wakelark.location.LocationMode.NONE
import app.wakelark.location.LocationMode.SEND
import app.wakelark.location.LocationResolver.Plan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationResolverTest {
    private val home = FixedPlace(29.80, -95.56, "Home area")

    @Test
    fun theOldSwitchMigratesAndAChosenModeWins() {
        assertEquals(SEND, LocationMode.migrate(null, true))
        assertEquals(NONE, LocationMode.migrate(null, false))
        assertEquals(NONE, LocationMode.migrate(null, null))
        assertEquals(ASK, LocationMode.migrate("ask", true))
        assertEquals(FIXED, LocationMode.migrate("fixed", false))
        assertEquals(NONE, LocationMode.migrate("bogus", false))
        assertEquals(SEND, LocationMode.migrate("bogus", true))
    }

    @Test
    fun everyModeOnAPlainRequest() {
        assertEquals(Plan.Device, LocationResolver.plan(SEND, "what's the weather", home))
        assertEquals(Plan.AskFirst, LocationResolver.plan(ASK, "what's the weather", home))
        assertEquals(Plan.NeedPlace, LocationResolver.plan(NONE, "what's the weather", home))
        assertEquals(Plan.Fixed(home), LocationResolver.plan(FIXED, "what's the weather", home))
        assertEquals(Plan.NeedPlace, LocationResolver.plan(FIXED, "what's the weather", null))
    }

    @Test
    fun aSpokenPlaceBeatsEveryMode() {
        for (m in LocationMode.entries) {
            assertEquals(Plan.Spoken("62701"), LocationResolver.plan(m, "weather in 62701", home))
            assertEquals(Plan.Spoken("Austin, Texas"), LocationResolver.plan(m, "weather in Austin, Texas", home))
            assertEquals(Plan.Spoken("Springfield"), LocationResolver.plan(m, "nearest gas station in Springfield", home))
        }
    }

    @Test
    fun atHomeIsTheFixedPlaceWhenThereIsOne() {
        for (m in LocationMode.entries) {
            assertEquals(Plan.Fixed(home), LocationResolver.plan(m, "weather at home", home))
            assertEquals(Plan.NeedPlace, LocationResolver.plan(m, "weather at home", null))
        }
    }

    @Test
    fun requestsThatNeedNoPlaceCarryNothingExceptTheFixedPlace() {
        assertEquals(Plan.Nothing, LocationResolver.plan(SEND, "set a timer for five minutes", home))
        assertEquals(Plan.Nothing, LocationResolver.plan(ASK, "tell me a joke", home))
        assertEquals(Plan.Nothing, LocationResolver.plan(NONE, "tell me a joke", home))
        assertEquals(Plan.Fixed(home), LocationResolver.plan(FIXED, "tell me a joke", home))
        assertEquals(Plan.Nothing, LocationResolver.plan(FIXED, "tell me a joke", null))
    }

    @Test
    fun headersFollowThePlan() {
        val dev = "29.80000,-95.56000;acc=10;age=5"
        assertEquals(mapOf("x-location-mode" to "send", "x-location" to dev), LocationResolver.headers(SEND, Plan.Device, dev, false))
        assertEquals(mapOf("x-location-mode" to "send"), LocationResolver.headers(SEND, Plan.Device, null, false))
        assertEquals(mapOf("x-location-mode" to "ask"), LocationResolver.headers(ASK, Plan.AskFirst, dev, false))
        assertEquals(mapOf("x-location-mode" to "ask", "x-location" to dev), LocationResolver.headers(ASK, Plan.AskFirst, dev, true))
        assertEquals(mapOf("x-location-mode" to "none"), LocationResolver.headers(NONE, Plan.NeedPlace, dev, false))
        assertEquals(mapOf("x-location-mode" to "send"), LocationResolver.headers(SEND, Plan.Spoken("62701"), dev, true))
        val f = LocationResolver.headers(FIXED, Plan.Fixed(home), dev, false)
        assertEquals("29.80000,-95.56000", f["x-location"])
        assertEquals("fixed", f["x-location-source"])
        assertEquals("Home%20area", f["x-location-label"])
    }

    @Test
    fun nearestGoesToTheAssistantExceptWithNoAccess() {
        assertFalse(LocationResolver.assistantHandlesNearby(NONE, "nearest gas station", home, true))
        assertFalse(LocationResolver.assistantHandlesNearby(NONE, "nearest gas station in Austin", home, true))
        assertTrue(LocationResolver.assistantHandlesNearby(ASK, "nearest gas station", null, false))
        assertTrue(LocationResolver.assistantHandlesNearby(FIXED, "nearest gas station", home, false))
        assertFalse(LocationResolver.assistantHandlesNearby(FIXED, "nearest gas station", null, false))
        assertTrue(LocationResolver.assistantHandlesNearby(SEND, "nearest gas station", null, true))
        assertFalse(LocationResolver.assistantHandlesNearby(SEND, "nearest gas station", null, false))   // no fix: Maps on the phone
        assertTrue(LocationResolver.assistantHandlesNearby(SEND, "nearest gas station in Austin", null, false))
    }

    @Test
    fun theFixedPlaceIsCleanedAndValidated() {
        assertEquals("Lake House", FixedPlace.cleanLabel("Lake <House>"))
        assertEquals("Fixed place", FixedPlace.cleanLabel("  <>  "))
        assertEquals(40, FixedPlace.cleanLabel("a".repeat(90)).length)
        assertNull(FixedPlace.of(91.0, 0.0, "x"))
        assertNull(FixedPlace.of(0.0, 181.0, "x"))
        assertNull(FixedPlace.of(null, 1.0, "x"))
        assertEquals("29.80000,-95.56000", FixedPlace.of(29.8, -95.56, "x")!!.coordinates)
    }
}

package app.wakelark.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same table as the bridge's test_location.py: both sides must read a place the same way. */
class SpokenPlaceTest {
    private val table = listOf(
        "weather in 62701" to "62701",
        "what's the weather for 62701-1234" to "62701",
        "what's the weather in Austin, Texas?" to "Austin, Texas",
        "weather in Austin Texas tomorrow" to "Austin Texas",
        "nearest gas station in Springfield, Illinois" to "Springfield, Illinois",
        "weather for the weekend in Paris" to "Paris",
        "weather in New York City right now" to "New York City",
        "what is the weather at home" to SpokenPlace.HOME,
        "nearest pharmacy near my house" to SpokenPlace.HOME,
        "what's the weather" to null,
        "is it raining in the area" to null,
        "weather in my backyard" to null,
        "put the umbrella in the car" to null,
        "remember to call sam in Austin" to null,
        "nearest gas station" to null,
        "weather in 10,001" to "10001", // the recognizer writes a spoken zip as a number
        "weather in 10 001" to "10001",
        "nearest gas station near 62,701" to "62701",
        "weather in 10,001,000" to null,
    )

    @Test
    fun spokenPlaceTable() {
        for ((text, want) in table) assertEquals(text, want, SpokenPlace.extract(text))
    }

    @Test
    fun needsLocation() {
        assertTrue(SpokenPlace.needsLocation("what's the weather"))
        assertTrue(SpokenPlace.needsLocation("nearest gas station"))
        assertTrue(SpokenPlace.needsLocation("coffee shops nearby"))
        assertFalse(SpokenPlace.needsLocation("set a timer"))
        assertFalse(SpokenPlace.needsLocation(""))
        assertFalse(SpokenPlace.needsLocation(null))
        assertNull(SpokenPlace.extract(null))
    }
}

package app.wakelark.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NearbyCommandTest {
    private fun what(s: String) = NearbyCommand.parse(s)?.what

    @Test
    fun catchesNearestAndNearMePhrasings() {
        val table = listOf(
            "nearest gas station" to "gas station",
            "the nearest gas station" to "gas station",
            "Find the nearest gas station." to "gas station",
            "where's the nearest pharmacy" to "pharmacy",
            "where is the closest hardware store" to "hardware store",
            "what's the closest coffee shop please" to "coffee shop",
            "take me to the nearest gas station" to "gas station",
            "navigate to the closest charging station" to "charging station",
            "find a pharmacy near me" to "pharmacy",
            "find me a gas station nearby" to "gas station",
            "show me taco places around here" to "taco places",
            "search for ice cream near me" to "ice cream",
            "are there any rest stops nearby" to "rest stops",
            "is there a car wash close by" to "car wash",
            "where can i find a bakery near me" to "bakery",
            "pizza near me" to "pizza",
            "coffee shops nearby" to "coffee shops",
            "hey isaac, nearest atm" to "atm",
            "can you find the nearest urgent care" to "urgent care",
        )
        for ((said, want) in table) assertEquals(said, want, what(said))
    }

    @Test
    fun leavesEverythingElseAlone() {
        val none = listOf(
            "is there anything nearby", "what is nearby", "call the nearest relative", "who is near me", "what's near me",
            "navigate to the hardware store", "take me home", "find my keys", "nearest", "near me", "the nearest one",
            "pause the music nearby", "set a timer", "how far is the airport", "tell me about the nearest star system in the galaxy tonight please",
            "listen to me", "look around here", "stay close by", "wait near me", "find it near me", "play something near me", "remind me when i am near the store",
        )
        for (said in none) assertNull(said, what(said))
    }

    @Test
    fun statementsEndingInNearbyAreNotSearches() {
        for (said in listOf("the kids are nearby", "mom is nearby", "mom's nearby", "he's nearby", "they were nearby", "the dog is near me", "we're close by")) {
            assertNull(said, what(said))
        }
        assertEquals("wendy's", what("wendy's nearby"))
        assertEquals("coffee shops", what("coffee shops nearby"))
    }

    @Test
    fun urisAreEncodedForMaps() {
        assertEquals("geo:0,0?q=gas%20station", NearbyCommand.geoUri("gas station"))
        assertEquals("https://www.google.com/maps/search/?api=1&query=gas%20station", NearbyCommand.webUri("gas station"))
        assertEquals("geo:0,0?q=caf%C3%A9%20%26%20bar", NearbyCommand.geoUri("café & bar"))
    }

    @Test
    fun reportIsOneShortLineWithoutDashes() {
        val r = NearbyCommand.report("gas stations")
        assertEquals("Showing gas stations near you in Maps.", r)
        assertEquals(false, r.contains('—'))
    }
}

class NearbyDirectiveTest {
    private val noon = java.time.LocalTime.NOON

    @Test
    fun theAssistantsOwnNearestDirectiveIsThePhonesSearchEvenWhenLocationGoesToTheAssistant() {
        // 2026-11-05 14:14: "[[do: find the nearest gas station]]" answered "I can't do that on the phone yet".
        val on = app.wakelark.commands.CommandClaim.switches(emptySet(), directive = true)
        val c = app.wakelark.commands.CommandClaim.of("find the nearest gas station", on, now = noon, shareLocation = true, directive = true)
        assertEquals(app.wakelark.commands.PhoneCommand.NEARBY, c?.command)
        assertEquals("gas station", (c as app.wakelark.commands.CommandClaim.Nearby).cmd.what)
    }

    @Test
    fun aSpokenNearestStillGoesToTheAssistantWhenLocationIsShared() {
        val on = app.wakelark.commands.CommandClaim.switches(emptySet(), directive = false)
        assertEquals(null, app.wakelark.commands.CommandClaim.of("nearest gas station", on, now = noon, shareLocation = true, directive = false))
    }

    @Test
    fun aZipOrCoordinateRidesInTheSearch() {
        assertEquals("gas station near 62701", NearbyCommand.parse("find the nearest gas station near 62701")?.what)
        assertEquals("gas station near 29.76,-95.37", NearbyCommand.parse("nearest gas station near 29.76,-95.37")?.what)
    }

    @Test
    fun spokenLines() {
        assertEquals("Showing gas stations near you in Maps.", NearbyCommand.lineFor("gas station", false))
        assertEquals("Showing pharmacies near you in Maps.", NearbyCommand.lineFor("pharmacy", false))
        assertEquals("Showing gas stations near you in Maps.", NearbyCommand.lineFor("gas stations", false))
        assertEquals("Maps is showing gas stations near 62701.", NearbyCommand.lineFor("gas station near 62701", true))
        assertEquals("Showing gas stations near that spot in Maps.", NearbyCommand.lineFor("gas station near 29.76,-95.37", false))
        assertEquals("Maps is showing coffee shops in Austin.", NearbyCommand.lineFor("coffee shop in Austin", true))
    }
}

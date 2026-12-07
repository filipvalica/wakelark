package app.wakelark.navigation

import app.wakelark.navigation.NavigationCommand.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavigationCommandTest {
    private fun p(s: String) = NavigationCommand.parse(s)

    @Test
    fun placesAndModes() {
        val table = listOf(
            "navigate to the hardware store" to NavigationCommand("the hardware store", Mode.DRIVE),
            "Hey Isaac, navigate to 12 Main Street." to NavigationCommand("12 main street", Mode.DRIVE),
            "directions to the airport please" to NavigationCommand("the airport", Mode.DRIVE),
            "get directions to Central Park" to NavigationCommand("central park", Mode.DRIVE),
            "take me to the train station" to NavigationCommand("the train station", Mode.DRIVE),
            "can you take me to work" to NavigationCommand("work", Mode.DRIVE),
            "take me home" to NavigationCommand("home", Mode.DRIVE),
            "navigate home" to NavigationCommand("home", Mode.DRIVE),
            "walk me home" to NavigationCommand("home", Mode.WALK),
            "walking directions to the library" to NavigationCommand("the library", Mode.WALK),
            "walk me to the museum" to NavigationCommand("the museum", Mode.WALK),
            "directions to the beach on foot" to NavigationCommand("the beach", Mode.WALK),
            "navigate to the park walking" to NavigationCommand("the park", Mode.WALK),
            "bike directions to the river trail" to NavigationCommand("the river trail", Mode.BIKE),
            "directions to the office by bike in google maps" to NavigationCommand("the office", Mode.BIKE),
            "start navigation to Sam's house" to NavigationCommand("sam's house", Mode.DRIVE),
            "open maps and navigate to the nearest gas station" to NavigationCommand("the nearest gas station", Mode.DRIVE),
            "drive me to the dentist" to NavigationCommand("the dentist", Mode.DRIVE),
            "navigate to 5th & Pine" to NavigationCommand("5th & pine", Mode.DRIVE),
            // Real places the earlier prefix filter refused (2026-10-29 review).
            "navigate to the car wash" to NavigationCommand("the car wash", Mode.DRIVE),
            "take me to Top Golf" to NavigationCommand("top golf", Mode.DRIVE),
            "take me to the next gas station" to NavigationCommand("the next gas station", Mode.DRIVE),
            "directions to Kitchen Supply Outlet" to NavigationCommand("kitchen supply outlet", Mode.DRIVE),
            "take me to Point Reyes" to NavigationCommand("point reyes", Mode.DRIVE),
            "show me the way to the station" to NavigationCommand("the station", Mode.DRIVE),
            "take me to the end of Main Street" to NavigationCommand("the end of main street", Mode.DRIVE),
        )
        for ((s, want) in table) assertEquals(s, want, p(s))
    }

    @Test
    fun ordinarySentencesStayWithTheAssistant() {
        for (s in listOf(
            "how do I navigate this menu", "take me through the recipe", "directions for the cake", "take me back",
            "take me to the next step", "take me back to the start", "take me to the beginning", "can you take me to the settings",
            "navigate to it", "what are the directions to the museum", "give me directions on how to bake bread",
            "take me to the last step", "navigate to the settings page", "the directions say to preheat the oven",
            "take me to my car", "take me to bed", "walk me through it", "take me to task", "",
            // Chores and sayings that only look like directions (2026-10-29 review).
            "I need directions to make pancakes", "give me directions to assemble the crib", "directions to bake bread",
            "bring me to tears", "the way to a man's heart is his stomach", "take me to the next page", "take me to the top of the page",
            "take me to the car", "navigate to the settings screen", "directions to fix the sink", "take me to play something",
        )) assertNull(s, p(s))
    }

    @Test
    fun unicodeLettersSurviveIntoTheDestination() {
        assertEquals(NavigationCommand("montréal", Mode.DRIVE), p("navigate to Montréal"))
        assertEquals(NavigationCommand("zürich hauptbahnhof", Mode.WALK), p("walk me to Zürich Hauptbahnhof"))
        assertEquals("google.navigation:q=montr%C3%A9al&mode=d", NavigationCommand.navigationUri(p("navigate to Montréal")!!.place, Mode.DRIVE))
    }

    @Test
    fun mapsLinks() {
        assertEquals("google.navigation:q=the%20hardware%20store&mode=d", NavigationCommand.navigationUri("the hardware store", Mode.DRIVE))
        assertEquals("google.navigation:q=40.1%2C-75.2&mode=w", NavigationCommand.navigationUri("40.1,-75.2", Mode.WALK))
        assertEquals("geo:0,0?q=5th%20%26%20pine", NavigationCommand.geoUri("5th & pine"))
        assertEquals("https://www.google.com/maps/dir/?api=1&destination=home&travelmode=bicycling", NavigationCommand.webUri("home", Mode.BIKE))
    }
}

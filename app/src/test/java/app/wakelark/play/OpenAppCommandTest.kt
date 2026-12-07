package app.wakelark.play

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAppCommandTest {
    @Test
    fun catchesOpenAndLaunch() {
        val table = listOf(
            "open spotify" to ("spotify" to false),
            "Open Spotify." to ("Spotify" to false),
            "open the spotify app" to ("spotify" to false),
            "launch the calculator" to ("calculator" to false),
            "please open google maps" to ("google maps" to false),
            "can you open my calendar please" to ("calendar" to false),
            "hey isaac, open youtube music" to ("youtube music" to false),
            "open up the camera" to ("camera" to false),
            "fire up pocket casts" to ("pocket casts" to false),
            "start the weather app" to ("weather" to true),
            "run the clock app" to ("clock" to true),
            "open amazon music for me" to ("amazon music" to false),
        )
        for ((said, want) in table) {
            val got = OpenAppCommand.parse(said)
            assertTrue(said, got != null)
            assertEquals(said, want.first, got!!.name)
            assertEquals(said, want.second, got.weak)
        }
    }

    @Test
    fun leavesEverythingElseAlone() {
        val none = listOf(
            "open", "open the app", "open an app", "open it", "open that", "open a new tab", "open the garage door", "open the window", "open the pod bay doors", "open the car", "open the fridge",
            "start over", "start the car", "start the stopwatch", "start a timer", "start the timer", "run a lap", "start it", "start the lights",
            "how do i open spotify", "what does open mean", "is spotify open", "i opened it", "do not open that",
            "open settings", "open the settings", "open wakelark settings", "open your settings", "open wakelark", "open the settings app", "open isaac",
            "open the screenshot", "launch the reminders", "open with the rest of the family tonight if you can make it",
        )
        for (s in none) assertNull(s, OpenAppCommand.parse(s))
    }

    @Test
    fun sentencesAboutOtherThingsAreNotApps() {
        val no = listOf("open your mind", "open my last email", "open its settings page", "open our schedule", "open the next one", "open their file")
        for (t in no) assertNull(t, OpenAppCommand.parse(t))
    }

    @Test
    fun noMatchGoesToTheAssistantForLongNamesAndWeakVerbs() {
        fun go(t: String) = OpenAppCommand.noMatchGoesToAssistant(OpenAppCommand.parse(t)!!)
        assertTrue(go("open the file I sent"))
        assertTrue(go("open the pull request page"))
        assertTrue(go("open the phone number from the email"))
        assertTrue(go("start the lawn mower"))
        assertTrue(!go("open spotify"))
        assertTrue(!go("launch zorbo player"))
    }

    @Test
    fun appWordsBeforeTheNameAreNotPartOfIt() {
        // v51 17:25: "open the app rainbow" and "open the app called AI" were searched as "app rainbow" and "app called AI".
        val table = listOf(
            "open the app rainbow" to "rainbow",
            "open the app called AI" to "AI",
            "open app called Spotify" to "Spotify",
            "open an app called Rainbow" to "Rainbow",
            "launch the application named Maps" to "Maps",
            "open the app store" to "app store",
            "open spotify" to "spotify",
        )
        for ((said, want) in table) assertEquals(said, want, OpenAppCommand.parse(said)?.name)
    }
}

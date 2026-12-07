package app.wakelark.play

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppMatcherTest {
    private fun apps(vararg labels: String) = labels.map { AppEntry(it, "pkg.${it.lowercase().replace(' ', '.')}") }
    private fun label(r: AppMatcher.Result) = (r as? AppMatcher.Result.One)?.app?.label

    private val installed = apps("Spotify", "Google Maps", "Maps", "Calculator", "Camera", "Google Calendar", "Calendar", "YouTube", "YouTube Music", "Pocket Casts",
        "Google Photos", "Gmail", "Clock", "Weather", "Files", "Phone", "Messages", "Google Play Store")

    @Test
    fun exactCaseAndThe() {
        assertEquals("Spotify", label(AppMatcher.match("spotify", installed)))
        assertEquals("Spotify", label(AppMatcher.match("SPOTIFY", installed)))
        assertEquals("Spotify", label(AppMatcher.match("the spotify app", installed)))
        assertEquals("Calculator", label(AppMatcher.match("the calculator", installed)))
        assertEquals("Maps", label(AppMatcher.match("maps", installed)))
        assertEquals("Google Maps", label(AppMatcher.match("google maps", installed)))
        assertEquals("Calendar", label(AppMatcher.match("my calendar", installed)))
        assertEquals("YouTube", label(AppMatcher.match("you tube", installed)))
        assertEquals("Pocket Casts", label(AppMatcher.match("pocketcasts", installed)))
        assertEquals("YouTube Music", label(AppMatcher.match("youtube music", installed)))
    }

    @Test
    fun partialWords() {
        assertEquals("Calculator", label(AppMatcher.match("calc", installed)))
        assertEquals("Google Photos", label(AppMatcher.match("photos", installed)))
        assertEquals("Google Play Store", label(AppMatcher.match("play store", installed)))
        assertEquals("Weather", label(AppMatcher.match("weath", installed)))
        assertEquals("Google Maps", label(AppMatcher.match("open the google maps app", installed)))
    }

    @Test
    fun aSlipInTheSpelling() {
        assertEquals("Spotify", label(AppMatcher.match("spotifi", installed)))
        assertEquals("Calculator", label(AppMatcher.match("calculater", installed)))
    }

    @Test
    fun twoCloseMatchesAsk() {
        val r = AppMatcher.match("google", installed)
        assertTrue(r.toString(), r is AppMatcher.Result.Close)
        val both = apps("Google Calendar", "Google Camera")
        val c = AppMatcher.match("google", both)
        assertTrue(c.toString(), c is AppMatcher.Result.Close)
        val y = AppMatcher.match("youtube", apps("YouTube Music", "YouTube Kids"))
        assertTrue(y is AppMatcher.Result.Close)
        assertEquals(setOf("YouTube Music", "YouTube Kids"), setOf((y as AppMatcher.Result.Close).a.label, y.b.label))
    }

    @Test
    fun noMatch() {
        assertEquals(AppMatcher.Result.None, AppMatcher.match("netflix", installed))
        assertEquals(AppMatcher.Result.None, AppMatcher.match("", installed))
        assertEquals(AppMatcher.Result.None, AppMatcher.match("the app", installed))
        assertEquals(AppMatcher.Result.None, AppMatcher.match("xyz", installed))
        assertEquals(AppMatcher.Result.None, AppMatcher.match("pod bay", installed))
    }

    @Test
    fun twoAppsWithTheSameLabelAreOne() {
        val dup = listOf(AppEntry("Files", "a.files"), AppEntry("Files", "b.files"))
        assertEquals("a.files", (AppMatcher.match("files", dup) as AppMatcher.Result.One).app.pkg)
    }

    @Test
    fun strictMatchingForOpen() {
        fun s(spoken: String) = label(AppMatcher.match(spoken, installed, strict = true))
        assertEquals("Spotify", s("spotify"))
        assertEquals("Calculator", s("calc"))
        assertEquals("Clock", s("the clock"))
        assertEquals("Google Maps", s("google maps"))
        // A label found inside a longer sentence is not an app.
        assertEquals(null, s("the phone number from the email"))
        assertEquals(null, s("files i sent yesterday"))
        // A short run inside a label needs a full word of four letters (see wellMatched below).
        assertEquals(true, AppMatcher.wellMatched(1.0, listOf("tv")))
        assertEquals(false, AppMatcher.wellMatched(2.0, listOf("tv")))
        assertEquals(true, AppMatcher.wellMatched(2.0, listOf("maps")))
        assertEquals(false, AppMatcher.wellMatched(2.7, listOf("open", "the", "phone")))
    }

    @Test
    fun suggestOffersUpToTwoCloseLabels() {
        fun sg(spoken: String) = AppMatcher.suggest(spoken, installed).map { it.label }
        assertEquals(listOf("Calendar"), sg("calender"))
        assertEquals(listOf("YouTube Music"), sg("youtubemusik").take(1))
        assertTrue(sg("spotifyy").contains("Spotify"))
        assertEquals(2, sg("google").size)
        assertEquals(emptyList<String>(), sg("netflix"))
        assertEquals(emptyList<String>(), sg(""))
        assertEquals(emptyList<String>(), sg("xyz"))
        assertEquals(emptyList<String>(), sg("the app"))
    }

    @Test
    fun suggestPutsTheBestTierFirst() {
        assertEquals("Google Maps", AppMatcher.suggest("google maps navigation", installed).first().label)
    }
}

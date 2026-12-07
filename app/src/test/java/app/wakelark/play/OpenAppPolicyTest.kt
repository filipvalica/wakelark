package app.wakelark.play

import app.wakelark.play.OpenAppPolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAppPolicyTest {
    private fun e(label: String) = AppEntry(label, "pkg." + label.lowercase().replace(' ', '.'))
    private val installed = listOf("Audible", "YouTube Music", "Spotify", "Calculator", "Google Maps", "Pocket Casts", "Gmail", "Clock", "Camera").map(::e)
    private val allowed = setOf("pkg.audible", "pkg.youtube.music")

    private fun decide(said: String, fromAssistant: Boolean, allow: Set<String> = allowed) =
        OpenAppPolicy.decide(OpenAppCommand.parse(said)!!, installed, allow, fromAssistant)

    @Test
    fun yourOwnWordsOpenAnyAppWhateverTheList() {
        for (said in listOf("open spotify", "open the calculator", "launch gmail", "open audible")) {
            assertTrue(said, decide(said, fromAssistant = false, allow = emptySet()) is Decision.Open)
        }
        assertEquals("Spotify", (decide("open spotify", false) as Decision.Open).app.label)
    }

    @Test
    fun theAssistantOpensOnlyAppsOnTheList() {
        assertEquals("Audible", (decide("open audible", true) as Decision.Open).app.label)
        assertEquals("YouTube Music", (decide("open youtube music", true) as Decision.Open).app.label)
        assertEquals("Spotify", (decide("open spotify", true) as Decision.NotOnList).app.label)
        assertEquals("Gmail", (decide("open gmail", true) as Decision.NotOnList).app.label)
        assertEquals("Calculator", (decide("open calc", true) as Decision.NotOnList).app.label)
    }

    @Test
    fun anEmptyListMeansTheAssistantOpensNothing() {
        assertTrue(decide("open audible", true, allow = emptySet()) is Decision.NotOnList)
    }

    @Test
    fun aListedAppThatIsNoLongerInstalledOpensNothing() {
        assertTrue(decide("open audible", true, allow = setOf("pkg.gone")) is Decision.NotOnList)
    }

    @Test
    fun twoCloseListedAppsAreAskedAbout() {
        val two = listOf("YouTube Music", "YouTube Kids").map(::e)
        val d = OpenAppPolicy.decide(OpenAppCommand.parse("open youtube")!!, two, two.map { it.pkg }.toSet(), true)
        assertTrue(d is Decision.Ask)
    }

    @Test
    fun anUnmatchedNameStaysOnThePhoneWithCloseLabels() {
        for (fromAssistant in listOf(false, true)) {
            val typo = decide("open audibel", fromAssistant) as Decision.NotFound   // a transposition is two slips: suggested, not opened
            assertEquals(listOf("Audible"), typo.options.map { it.label })
        }
        val d = decide("open netflix", false) as Decision.NotFound
        assertEquals("netflix", d.name)
        assertTrue(d.options.isEmpty())
        assertEquals("I couldn't find netflix.", OpenAppPolicy.notFound(d.name, d.options))
    }

    @Test
    fun oneSlipStillOpens() {
        assertEquals("Spotify", (decide("open spotifi", false) as Decision.Open).app.label)
    }

    @Test
    fun longNamesAndWeakVerbsStillReachTheAssistantButNeverFromTheAssistant() {
        assertEquals(Decision.ToAssistant, decide("open the file I sent", false))
        assertEquals(Decision.ToAssistant, decide("start the lawn mower", false))
        assertTrue(decide("open the file I sent", true) is Decision.NotFound)
        assertTrue(decide("start the lawn mower", true) is Decision.NotFound)
    }

    @Test
    fun lines() {
        assertEquals("Spotify isn't on your list of apps the assistant can open. You can add it in Settings.", OpenAppPolicy.notOnList("Spotify"))
        val a = e("Audible"); val b = e("Audio Books")
        assertEquals("I couldn't find audio. Did you mean Audible?", OpenAppPolicy.notFound("audio", listOf(a)))
        assertEquals("I couldn't find audio. Did you mean Audible or Audio Books?", OpenAppPolicy.notFound("audio", listOf(a, b)))
        for (l in listOf(OpenAppPolicy.notOnList("A"), OpenAppPolicy.notFound("x", listOf(a, b)))) assertTrue(l, !l.contains('—') && !l.contains('–'))
    }
}

package app.wakelark.play

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayReportTest {
    private fun app(name: String, search: Boolean = true) = testPlayApp(name, search)
    private val spotify = app("Spotify")
    private val audible = app("Audible")

    @Test
    fun theLineBeforeTheMusic() {
        val c = PlayCommand("queen")
        assertEquals("Playing queen on Spotify.", PlayReport.line(c, spotify, hasSession = true))
        assertEquals("Playing queen on Spotify.", PlayReport.line(c, spotify, hasSession = false))
    }

    @Test
    fun anAppThatCannotBeSearchedSaysSo() {
        val c = PlayCommand("dune")
        assertEquals(PlayCommand(""), PlayReport.effective(c, audible))
        assertEquals("Resuming Audible. It can't search by voice.", PlayReport.line(c, audible, hasSession = true))
        assertEquals("Opening Audible. It can't start playing on its own.", PlayReport.line(c, audible, hasSession = false))
        assertEquals(c, PlayReport.effective(c, spotify))
    }

    @Test
    fun afterTheAttempt() {
        val c = PlayCommand("queen")
        val line = PlayReport.line(c, spotify, true)
        assertEquals(line, PlayReport.afterOutcome(line, c, spotify, Delivered.OPENED))
        assertEquals("$line If nothing opens, tap the notification.", PlayReport.afterOutcome(line, c, spotify, Delivered.OPENED_AND_NOTIFIED))
        assertEquals("queen is ready on Spotify. Tap the notification to play.", PlayReport.afterOutcome(line, c, spotify, Delivered.NOTIFIED))
        assertEquals("Ready on Spotify. Tap the notification to play.", PlayReport.afterOutcome(line, PlayCommand(""), spotify, Delivered.NOTIFIED))
        assertEquals("I couldn't start Spotify. Try again when you stop.", PlayReport.afterOutcome(line, c, spotify, Delivered.NOTHING))
    }

    @Test
    fun saysOnceWhenPlaybackCannotBeChecked() {
        assertEquals(PlayReport.CANNOT_CHECK, PlayReport.cannotCheckLine(false))
        assertEquals(null, PlayReport.cannotCheckLine(true))
        assertEquals(false, PlayReport.CANNOT_CHECK.contains("\u2014"))
    }
}

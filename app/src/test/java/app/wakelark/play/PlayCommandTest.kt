package app.wakelark.play

import app.wakelark.media.MediaCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayCommandTest {
    private fun p(s: String, extra: List<String> = emptyList()) = PlayCommand.parse(s, extra)

    private data class Want(val query: String, val service: String? = null, val kind: Kind = Kind.MUSIC, val focus: PlayCommand.Focus = PlayCommand.Focus.ANY)

    @Test
    fun catchesPlayByName() {

        val table = listOf(
            "play Nelly's greatest hits" to Want("Nelly's greatest hits"),
            "Play Nelly's greatest hits on YouTube Music" to Want("Nelly's greatest hits", "youtube music"),
            "play shake it off by taylor swift" to Want("shake it off", focus = PlayCommand.Focus.SONG),
            "play wonderwall on spotify" to Want("wonderwall", "spotify"),
            "hey isaac, play wonderwall on spotify" to Want("wonderwall", "spotify"),
            "can you play the beatles please" to Want("the beatles"),
            "play me some queen" to Want("queen"),
            "put on some queen on amazon music" to Want("queen", "amazon music"),
            "put on some jazz" to Want("jazz", focus = PlayCommand.Focus.GENRE),
            "put on the abbey road album" to Want("abbey road", focus = PlayCommand.Focus.ALBUM),
            "listen to the beatles" to Want("the beatles"),
            "listen to taylor swift on pandora" to Want("taylor swift", "pandora"),
            "play some jazz" to Want("jazz", focus = PlayCommand.Focus.GENRE),
            "play classic rock music" to Want("classic rock", focus = PlayCommand.Focus.GENRE),
            "play songs by adele" to Want("adele", focus = PlayCommand.Focus.ARTIST),
            "play a song by adele" to Want("adele", focus = PlayCommand.Focus.ARTIST),
            "play the album abbey road by the beatles" to Want("abbey road", focus = PlayCommand.Focus.ALBUM),
            "play my workout playlist" to Want("my workout", focus = PlayCommand.Focus.PLAYLIST),
            "play the playlist road trip" to Want("road trip", focus = PlayCommand.Focus.PLAYLIST),
            "play the artist taylor swift" to Want("taylor swift", focus = PlayCommand.Focus.ARTIST),
            "play the song hello" to Want("hello", focus = PlayCommand.Focus.SONG),
            "play it by adele" to null,
            "play something on youtube music" to Want("", "youtube music"),
            "play on spotify" to Want("", "spotify"),
            "play spotify" to Want("", "spotify"),
            "play some music on tidal" to Want("", "tidal"),
            "play something" to Want(""),
            "play some music" to Want(""),
            "play anything" to Want(""),
            "play the daily podcast" to Want("daily", kind = Kind.PODCAST),
            "play hardcore history podcast on pocket casts" to Want("hardcore history", "pocket casts", Kind.PODCAST),
            "play the podcast serial" to Want("serial", kind = Kind.PODCAST),
            "play my podcast" to Want("", kind = Kind.PODCAST),
            "play my audiobook" to Want("", kind = Kind.AUDIOBOOK),
            "play the audiobook" to Want("", kind = Kind.AUDIOBOOK),
            "play the audiobook dune" to Want("dune", kind = Kind.AUDIOBOOK),
            "play dune audiobook" to Want("dune", kind = Kind.AUDIOBOOK),
            "resume dune on audible" to Want("dune", "audible"),
            "resume my audiobook on audible" to Want("", "audible", Kind.AUDIOBOOK),
            "resume my book" to Want("", kind = Kind.AUDIOBOOK),
            "resume the book" to Want("", kind = Kind.AUDIOBOOK),
            "resume the podcast" to Want("", kind = Kind.PODCAST),
            "start playing queen" to Want("queen"),
            "play the beatles on google music" to Want("the beatles", "google music"),
            "play the news podcast on google podcasts" to Want("news", "google podcasts", Kind.PODCAST),
            "play Phoebe Bridgers on Tidal app" to Want("Phoebe Bridgers", "tidal"),
            "play Radiohead on my Spotify" to Want("Radiohead", "spotify"),
            "play the Simon & Garfunkel" to Want("the Simon & Garfunkel"),
        )
        for ((said, want) in table) {
            val got = p(said)
            if (want == null) { assertNull(said, got); continue }
            assertTrue("$said -> $got", got != null)
            assertEquals("$said query", want.query, got!!.query)
            assertEquals("$said service", want.service, got.serviceWords)
            assertEquals("$said kind", want.kind, got.kind)
            assertEquals("$said focus", want.focus, got.focus)
        }
    }

    @Test
    fun theLatestEpisode() {
        val c = p("play the latest episode of hardcore history")!!
        assertEquals("hardcore history", c.query)
        assertEquals(Kind.PODCAST, c.kind)
        assertTrue(c.latest)
        assertEquals("hardcore history latest episode", c.searchQuery)
        assertEquals("Playing the latest episode of hardcore history on Pocket Casts.", c.report("Pocket Casts"))
        assertTrue(p("play the newest episode of the daily on spotify")!!.latest)
        assertEquals("spotify", p("play the newest episode of the daily on spotify")!!.serviceWords)
        assertEquals("the daily", p("play the newest episode of the daily on spotify")!!.query)
    }

    @Test
    fun plainPlayStaysWithTheMediaKeys() {
        for (s in listOf("play", "resume", "play music", "play the music", "play my music", "continue the book", "unpause", "keep playing",
            "play the next song", "play the previous track", "start playing", "resume music", "resume playing")) {
            assertNull(s, p(s))
            if (s != "resume playing") assertTrue(s, MediaCommand.parse(s) != null)
        }
    }

    @Test
    fun questionsAndSentencesGoToTheAssistant() {
        val none = listOf(
            "what is a good alarm app", "play is a word", "how loud is too loud", "how do i play the guitar", "what should i play",
            "play it again", "play it safe", "play it by ear", "play dead", "play along", "play with the dog", "play a game", "play games with me", "play chess",
            "play the piano", "play the guitar for me", "play fair", "play the fool", "play the video", "play ball", "play in the background", "play around",
            "listen to me", "listen to this", "listen to what i said", "listen to my heart", "listen to the instructions", "listen to him", "listen up",
            "put on the brakes", "put on my jacket", "put on a pot of coffee", "put on the kettle", "put on a timer", "put on my shoes",
            "resume the timer", "resume the stopwatch", "resume", "resume it", "resume the conversation", "resume my work",
            "play something for a road trip", "play something upbeat", "surprise me", "play whatever you like", "play something relaxing for the kids",
            "i play soccer on sundays", "can you recommend a music app", "which music app is best", "turn on the radio", "open spotify",
            "spotify is down", "listen", "stream", "start playing games",
        )
        for (s in none) assertNull(s, p(s))
    }

    @Test
    fun anAppThatIsNotInTheTableCanBeNamedByItsLabel() {
        assertNull(p("play queen on retro player")!!.serviceWords)
        val c = p("play queen on retro player", listOf("Retro Player"))!!
        assertEquals("queen", c.query)
        assertEquals("retro player", c.serviceWords)
        assertEquals("retro player", p("play on the Retro Player app", listOf("Retro Player"))!!.serviceWords)
    }

    @Test
    fun youtubeMusicBeatsYoutube() {
        assertEquals("youtube music", p("play queen on youtube music")!!.serviceWords)
        assertEquals("youtube", p("play queen on youtube")!!.serviceWords)
        assertEquals("YouTube Music", MusicServices.byPhrase(p("play queen on you tube music")!!.serviceWords!!)?.name)
    }

    @Test
    fun extrasCarryTheFocus() {
        assertEquals(mapOf(PlayCommand.EXTRA_FOCUS to "vnd.android.cursor.item/*"), p("play queen")!!.extras())
        assertEquals(mapOf(PlayCommand.EXTRA_FOCUS to "vnd.android.cursor.item/*"), p("play something")!!.extras())
        val song = p("play shake it off by taylor swift")!!.extras()
        assertEquals("vnd.android.cursor.item/audio", song[PlayCommand.EXTRA_FOCUS])
        assertEquals("shake it off", song["android.intent.extra.title"])
        assertEquals("taylor swift", song["android.intent.extra.artist"])
        assertEquals("taylor swift", p("play songs by taylor swift")!!.extras()["android.intent.extra.artist"])
        assertEquals("vnd.android.cursor.item/artist", p("play songs by taylor swift")!!.extras()[PlayCommand.EXTRA_FOCUS])
        assertEquals("abbey road", p("play the album abbey road")!!.extras()["android.intent.extra.album"])
        assertEquals("road trip", p("play the playlist road trip")!!.extras()["android.intent.extra.playlist"])
        assertEquals("jazz", p("play some jazz")!!.extras()["android.intent.extra.genre"])
    }

    @Test
    fun theReportIsOneShortLine() {
        assertEquals("Playing Nelly's greatest hits on YouTube Music.", p("play Nelly's greatest hits")!!.report("YouTube Music"))
        assertEquals("Playing music on Spotify.", p("play something")!!.report("Spotify"))
        assertEquals("Playing your audiobook on Audible.", p("play my audiobook")!!.report("Audible"))
        assertEquals("Playing your podcast on Pocket Casts.", p("play my podcast")!!.report("Pocket Casts"))
        assertEquals("Play Nelly on Spotify", PlayCommand("Nelly").tapTitle("Spotify"))
        assertEquals("Play on Spotify", PlayCommand("").tapTitle("Spotify"))
    }

    @Test
    fun noEmDashesInTheLines() {
        val lines = listOf(PlayCommand("x").report("A"), PlayReport.NO_APP, PlayReport.notInstalled("A"), PlayReport.TAP_LINE,
            OpenAppCommand.report("A"), OpenAppCommand.noMatch("a"), OpenAppCommand.closeQuestion("A", "B"), ChoiceAnswer.question(listOf("A", "B", "C")))
        for (l in lines) assertTrue(l, !l.contains('—') && !l.contains('–'))
    }

    @Test
    fun sayingsAndThingsKeptOnThePhoneGoToTheAssistant() {
        val no = listOf(
            "play the last message", "play the recording", "play the voicemail", "play my voicemail from mom", "play the audio note",
            "play twenty questions", "play 20 questions", "play devil's advocate", "play the odds", "let's play hide and seek",
            "play a word game", "play a game", "play the video I sent", "play back", "play back the recording", "play trivia", "play the new voice memo",
        )
        for (t in no) assertNull(t, p(t))
        // Titles that merely start with one of those words still play.
        assertEquals("Message in a Bottle", p("play Message in a Bottle")?.query)
    }

    @Test
    fun latestNeedsEpisodeOrPodcast() {
        val last = p("play the last of us")
        assertEquals(false, last?.latest)
        assertEquals(Kind.MUSIC, last?.kind)
        val adele = p("play the new from Adele")
        assertEquals(false, adele?.latest)
        assertEquals(true, p("play the latest episode of hardcore history")!!.latest)
        assertEquals(true, p("play the latest from hardcore history podcast")!!.latest)
        assertEquals("hardcore history", p("play the latest from hardcore history podcast")!!.query)
        assertEquals(true, p("play the newest episode from the daily")!!.latest)
    }

    @Test
    fun playMeASongIsAnythingNotTheWordSong() {
        for (t in listOf("play me a song", "play a song", "play me a tune")) {
            val c = p(t)!!
            assertTrue(t, c.isAnything)
        }
    }

    @Test
    fun anAppLabelOfGenericWordsDoesNotCaptureMusic() {
        val extra = listOf("Music", "Radio", "Podcasts", "Audio Player", "Media")
        assertNull(p("play music", extra))
        assertNull(p("play the music", extra))
        assertEquals(null, p("play jazz on music", extra)?.serviceWords)
        // A real name still works.
        assertEquals("retro player", p("play jazz on retro player", listOf("Retro Player"))?.serviceWords)
        assertEquals(listOf("Retro Player"), InstalledPlayApps.usable(extra + "Retro Player"))
    }
}

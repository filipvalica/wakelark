package app.wakelark.play

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayTargetsTest {
    private fun app(name: String, search: Boolean = true) = testPlayApp(name, search)
    private val spotify = app("Spotify")
    private val ytm = app("YouTube Music")
    private val pandora = app("Pandora")
    private val audible = app("Audible")
    private val pocket = app("Pocket Casts")
    private val youtube = app("YouTube")
    private fun use(t: PlayTargets.Target) = (t as? PlayTargets.Target.Use)?.app?.name

    @Test
    fun aNamedServiceWins() {
        val env = PlayEnv(listOf(spotify, ytm), sessions = listOf(spotify.pkg), setting = spotify.pkg)
        assertEquals("YouTube Music", use(PlayTargets.choose(PlayCommand("x", "youtube music"), env)))
        assertEquals("YouTube Music", use(PlayTargets.choose(PlayCommand("x", "google music"), env)))
        assertEquals("YouTube Music", use(PlayTargets.choose(PlayCommand("x", "google podcasts", Kind.PODCAST), env)))
        assertEquals(PlayTargets.Target.NotInstalled("Pandora"), PlayTargets.choose(PlayCommand("x", "pandora"), env))
        assertEquals(PlayTargets.Target.NotInstalled("Tidal"), PlayTargets.choose(PlayCommand("x", "tidal"), env))
    }

    @Test
    fun youtubeIsOnlyUsedWhenNamed() {
        val env = PlayEnv(listOf(youtube), sessions = listOf(youtube.pkg))
        assertEquals(PlayTargets.Target.NoApp, PlayTargets.choose(PlayCommand("x"), env))
        assertEquals("YouTube", use(PlayTargets.choose(PlayCommand("x", "youtube"), env)))
    }

    @Test
    fun anAppNotInTheTableIsMatchedByLabel() {
        val retro = PlayApp("com.example.retro", "Retro Player", null, handlesSearch = true)
        val env = PlayEnv(listOf(spotify, retro))
        assertEquals("Retro Player", use(PlayTargets.choose(PlayCommand("x", "retro player"), env)))
        assertEquals(PlayTargets.Target.NotInstalled("nonesuch"), PlayTargets.choose(PlayCommand("x", "nonesuch"), env))
        // An app that handles the intent counts as a music app when nothing is named.
        assertEquals("Retro Player", use(PlayTargets.choose(PlayCommand("x"), PlayEnv(listOf(retro)))))
    }

    @Test
    fun automaticOrderIsSettingThenSessionThenOnlyThenAsk() {
        val both = listOf(spotify, ytm, pandora)
        assertEquals("Pandora", use(PlayTargets.choose(PlayCommand("x"), PlayEnv(both, listOf(ytm.pkg), setting = pandora.pkg))))
        assertEquals("YouTube Music", use(PlayTargets.choose(PlayCommand("x"), PlayEnv(both, listOf("not.in.pool", ytm.pkg, spotify.pkg)))))
        assertEquals("Spotify", use(PlayTargets.choose(PlayCommand("x"), PlayEnv(listOf(spotify)))))
        val ask = PlayTargets.choose(PlayCommand("x"), PlayEnv(both)) as PlayTargets.Target.Ask
        assertEquals(listOf("YouTube Music", "Spotify", "Pandora"), ask.options.map { it.name })
        assertEquals(PlayTargets.Target.NoApp, PlayTargets.choose(PlayCommand("x"), PlayEnv(emptyList())))
    }

    @Test
    fun aSavedAppThatIsGoneIsIgnored() {
        assertEquals("Spotify", use(PlayTargets.choose(PlayCommand("x"), PlayEnv(listOf(spotify), setting = "gone.app"))))
        val ask = PlayTargets.choose(PlayCommand("x"), PlayEnv(listOf(spotify, ytm), setting = "gone.app"))
        assertTrue(ask is PlayTargets.Target.Ask)
    }

    @Test
    fun askNamesAtMostThree() {
        val four = listOf(spotify, ytm, pandora, app("Tidal"))
        assertEquals(3, (PlayTargets.choose(PlayCommand("x"), PlayEnv(four)) as PlayTargets.Target.Ask).options.size)
    }

    @Test
    fun podcastsAndBooksPreferADedicatedApp() {
        val env = PlayEnv(listOf(spotify, ytm, pocket, audible), sessions = listOf(spotify.pkg), setting = spotify.pkg)
        assertEquals("Pocket Casts", use(PlayTargets.choose(PlayCommand("x", kind = Kind.PODCAST), env)))
        assertEquals("Audible", use(PlayTargets.choose(PlayCommand("", kind = Kind.AUDIOBOOK), env)))
        // No dedicated app: a music app that also does them, by setting or session.
        val noDedicated = PlayEnv(listOf(spotify, ytm), sessions = listOf(ytm.pkg))
        assertEquals("YouTube Music", use(PlayTargets.choose(PlayCommand("x", kind = Kind.PODCAST), noDedicated)))
        // Nothing fits an audiobook: fall back to the music apps (Spotify does audiobooks).
        assertEquals("Spotify", use(PlayTargets.choose(PlayCommand("", kind = Kind.AUDIOBOOK), PlayEnv(listOf(app("Pandora"), spotify)))))
        // Music never lands in a podcast or book app.
        assertEquals("Spotify", use(PlayTargets.choose(PlayCommand("x"), PlayEnv(listOf(pocket, audible, spotify), sessions = listOf(audible.pkg)))))
    }

    @Test
    fun settingsChoices() {
        val installed = listOf(pandora, audible, spotify, PlayApp("com.example.retro", "Retro Player", null, handlesSearch = true), ytm)
        val c = MusicAppChoices.choices(installed, "Automatic (the app you last played)")
        assertEquals(listOf("Automatic (the app you last played)", "YouTube Music", "Spotify", "Pandora", "Retro Player"), c.map { it.label })
        assertEquals("", c[0].pkg)
        assertEquals(0, MusicAppChoices.selected(c, ""))
        assertEquals(0, MusicAppChoices.selected(c, "gone.app"))
        assertEquals(2, MusicAppChoices.selected(c, spotify.pkg))
        assertEquals("Spotify", MusicAppChoices.summary(c, spotify.pkg))
        assertEquals("Automatic (the app you last played)", MusicAppChoices.summary(c, ""))
    }

    @Test
    fun bareTakeoverNeedsNotificationAccess() {
        assertEquals(true, PlayTargets.takeOverBarePlay(hasNotificationAccess = true, sessionCount = 0, canOpenNow = true))
        // Without access "no sessions" proves nothing: the media key stays in charge.
        assertEquals(false, PlayTargets.takeOverBarePlay(hasNotificationAccess = false, sessionCount = 0, canOpenNow = true))
        assertEquals(false, PlayTargets.takeOverBarePlay(true, 1, true))
        assertEquals(false, PlayTargets.takeOverBarePlay(true, 0, false))
    }

    @Test
    fun aSessionTakesASearchOnlyWithPlayFromSearch() {
        assertEquals(true, PlayLauncher.sessionCanTake(false, PlayLauncher.ACTION_PLAY_FROM_SEARCH or PlayLauncher.ACTION_PLAY))
        assertEquals(false, PlayLauncher.sessionCanTake(false, PlayLauncher.ACTION_PLAY))
        assertEquals(false, PlayLauncher.sessionCanTake(false, 0L))
        assertEquals(false, PlayLauncher.sessionCanTake(false, null))
        assertEquals(true, PlayLauncher.sessionCanTake(true, PlayLauncher.ACTION_PLAY))
        assertEquals(true, PlayLauncher.sessionCanTake(true, PlayLauncher.ACTION_PLAY_PAUSE))
        assertEquals(true, PlayLauncher.sessionCanTake(true, null))
        assertEquals(false, PlayLauncher.sessionCanTake(true, 0L))
    }
}

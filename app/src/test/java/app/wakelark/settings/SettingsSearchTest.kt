package app.wakelark.settings

import app.wakelark.settings.SettingsSearch.Item
import app.wakelark.settings.SettingsSearch.Match
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {
    private val items = listOf(
        Item("music_app", "Music app for play commands", "Used when you ask to play something without naming an app.", listOf("player", "spotify", "youtube music")),
        Item("open_apps", "Apps the assistant can open", "A permission list: only these apps open when the assistant asks.", listOf("permission", "allow", "access", "launch")),
        Item("wake_clips", "Save wake audio for tuning", "Sends the audio before each wake phrase to your server.", listOf("recordings", "privacy", "training")),
        Item("cue_mode", "Cue style", "Tones, spoken or off.", listOf("beep", "sound", "tone")),
        Item("tts_rate", "Speech speed", "How fast replies are spoken.", listOf("talk", "slow", "fast", "rate")),
        Item("command_alarms", "Alarms", "Set, delete and list alarms.", listOf("clock", "wake up")),
    )

    @Test
    fun titleBeatsSynonymBeatsDescription() {
        val hits = SettingsSearch.search(items, "wake")
        assertEquals(listOf("wake_clips", "command_alarms"), hits.map { it.item.key })
        assertTrue(hits[0].score > hits[1].score)
        assertEquals(setOf("music_app", "open_apps"), SettingsSearch.search(items, "app").map { it.item.key }.toSet())
    }

    @Test
    fun synonymsFindTheRow() {
        assertEquals("open_apps", SettingsSearch.search(items, "permission").first().item.key)
        assertEquals("open_apps", SettingsSearch.search(items, "access").first().item.key)
        assertEquals("cue_mode", SettingsSearch.search(items, "beep").first().item.key)
        assertEquals("wake_clips", SettingsSearch.search(items, "recordings").first().item.key)
    }

    @Test
    fun everyWordMustMatch() {
        assertEquals(listOf("music_app"), SettingsSearch.search(items, "music app").map { it.item.key }.take(1))
        assertTrue(SettingsSearch.search(items, "music zebra").isEmpty())
    }

    @Test
    fun pluralAndSingularMeet() {
        assertEquals("command_alarms", SettingsSearch.search(items, "alarm").first().item.key)
        assertEquals("command_alarms", SettingsSearch.search(items, "alarms").first().item.key)
    }

    @Test
    fun blankAndPunctuationQueriesFindNothing() {
        assertTrue(SettingsSearch.search(items, "").isEmpty())
        assertTrue(SettingsSearch.search(items, "  ?! ").isEmpty())
    }

    @Test
    fun caseDoesNotMatter() {
        assertEquals("tts_rate", SettingsSearch.search(items, "SPEECH").first().item.key)
    }

    @Test
    fun findResolvesASpokenPhrase() {
        assertEquals(Match.One(items[3]), SettingsSearch.find(items, "the cue style settings"))
        assertEquals(Match.One(items[2]), SettingsSearch.find(items, "save wake audio"))
        assertEquals(Match.None, SettingsSearch.find(items, "brightness"))
        assertEquals(Match.None, SettingsSearch.find(items, "the settings"))
    }

    @Test
    fun findReportsATieInsteadOfGuessing() {
        val tie = listOf(Item("a", "Wake word"), Item("b", "Wake clips"))
        val m = SettingsSearch.find(tie, "wake")
        assertTrue(m is Match.Several)
        assertEquals(2, (m as Match.Several).items.size)
    }

    @Test
    fun spokenForms() {
        val cases = mapOf(
            "open cue style settings" to ("cue style" to false),
            "Hey Isaac, take me to the speech speed setting" to ("speech speed" to false),
            "show me the music app settings please" to ("music app" to false),
            "open setting save wake audio" to ("save wake audio" to true),
            "take me to the setting for wake clips" to ("wake clips" to true),
            "open the setting called cue style" to ("cue style" to true),
            "take me to the settings speech speed" to ("speech speed" to true),
        )
        for ((said, want) in cases) {
            val c = SettingsOpenCommand.parse(said)
            assertEquals(said, want.first, c?.phrase)
            assertEquals(said, want.second, c?.explicit)
        }
    }

    @Test
    fun notASettingsRequest() {
        for (said in listOf("open settings", "open the settings", "open spotify", "take me to that setting", "open it", "open wifi settings", "open phone settings",
            "what is the weather", "open the garage door", "set a timer for ten minutes")) assertNull(said, SettingsOpenCommand.parse(said))
    }

    @Test
    fun spokenLines() {
        assertEquals("I couldn't find a setting called foo.", SettingsOpenCommand.notFound("foo"))
        assertEquals("Which one: Wake word or Wake clips?", SettingsOpenCommand.ask(listOf("Wake word", "Wake clips")))
        assertEquals("Which one: A, B or C?", SettingsOpenCommand.ask(listOf("A", "B", "C")))
    }
}

class SettingsOpenReplyTest {
    private val items = listOf(Item("cue_mode", "Cue style", "", listOf("beep")), Item("wake_word", "Wake word"), Item("wake_clips", "Save wake audio for tuning"))

    @Test
    fun oneMatchOpens() {
        val r = SettingsOpenReply.of(items, SettingsOpenCommand("cue style", false), fromAssistant = false)
        assertEquals(SettingsOpenReply.Open("cue_mode", "Cue style", "Opening Cue style."), r)
    }

    @Test
    fun aTieAsksWhich() {
        val r = SettingsOpenReply.of(items, SettingsOpenCommand("wake", false), fromAssistant = false)
        assertTrue(r is SettingsOpenReply.Say && r.line.startsWith("Which one:"))
    }

    @Test
    fun noMatchIsPassedOnOnlyWhenSpokenAndNotExplicit() {
        assertEquals(SettingsOpenReply.PassOn, SettingsOpenReply.of(items, SettingsOpenCommand("brightness", false), fromAssistant = false))
        assertEquals(SettingsOpenReply.Say("I couldn't find a setting called brightness."), SettingsOpenReply.of(items, SettingsOpenCommand("brightness", true), false))
        assertEquals(SettingsOpenReply.Say("I couldn't find a setting called brightness."), SettingsOpenReply.of(items, SettingsOpenCommand("brightness", false), true))
    }
}

class SettingsMissingNameTest {
    private val items = listOf(
        SettingsSearch.Item("cue_mode", "Sound cues", "Tones, spoken or off.", listOf("beep", "tone", "chime", "spoken cues", "cue style", "cues")),
        SettingsSearch.Item("cue_sounds", "Choose tones", "Pick the tone for ready, thinking, done and heard you.", listOf("ready tone", "done tone", "heard you", "cue sounds")),
        SettingsSearch.Item("cue_volume", "Cue volume", "", listOf("beep volume", "loud", "quiet")),
    )

    @Test
    fun aPhraseNamingAMissingSettingIsNotOpenedAsANeighbour() {
        for (p in listOf("sound and vibration", "vibration", "sound and vibrations")) {
            val r = SettingsOpenReply.of(items, SettingsOpenCommand(p, true), fromAssistant = false)
            assertTrue("$p -> $r", r is SettingsOpenReply.Say && r.line.startsWith("I couldn't find"))
        }
    }
}

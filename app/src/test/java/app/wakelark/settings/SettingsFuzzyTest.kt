package app.wakelark.settings

import app.wakelark.settings.SettingsSearch.Item
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsFuzzyTest {
    private val items = listOf(
        Item("cue_mode", "Cue style", "Tones, spoken or off.", listOf("beep", "sound")),
        Item("tts_rate", "Speech speed", "How fast replies are spoken.", listOf("talk", "slow", "fast")),
        Item("theme", "Theme", "Light or dark.", listOf("dark mode")),
        Item("wake_phrase", "Wake phrase", "", listOf("wake word")),
        Item("open_apps", "Apps the assistant can open"),
    )

    private fun keys(phrase: String) = SettingsFuzzy.find(items, phrase).map { it.key }

    @Test
    fun theMishearingFromTheDeskTestFindsCueStyle() {
        assertEquals(listOf("cue_mode"), keys("Hue style preferences"))
        assertEquals(listOf("cue_mode"), keys("hue style"))
        assertEquals(listOf("cue_mode"), keys("queue style"))
    }

    @Test
    fun spellingSlipsAndSwappedLettersMatch() {
        assertEquals(listOf("tts_rate"), keys("speech speeed"))
        assertEquals(listOf("theme"), keys("theem"))
        assertEquals(listOf("wake_phrase"), keys("wake phrasse"))
    }

    @Test
    fun wordsThatAreNotSettingsFindNothing() {
        for (p in listOf("bathroom", "zebra", "garage door", "brightness", "the settings", "")) assertTrue(p, keys(p).isEmpty())
    }

    @Test
    fun twoCloseNamesComeBackTogether() {
        val two = items + Item("que_mode", "Que style")
        assertEquals(listOf("cue_mode", "que_mode"), SettingsFuzzy.find(two, "hue style").map { it.key })
    }

    @Test
    fun similarityRanges() {
        assertEquals(1.0, SettingsFuzzy.wordSimilarity("cue", "cue"), 0.0)
        assertTrue(SettingsFuzzy.wordSimilarity("cue", "hue") > 0.8)
        assertTrue(SettingsFuzzy.wordSimilarity("cue", "zebra") < 0.3)
        assertEquals(1.0, SettingsFuzzy.editDistance("theme", "theem"), 0.0)
        assertEquals(0.4, SettingsFuzzy.editDistance("cue", "hue"), 1e-9)
    }

    @Test
    fun replyOpensOneCloseRowAndAsksAboutTwo() {
        val r = SettingsOpenReply.of(items, SettingsOpenCommand("Hue style preferences", true), fromAssistant = false)
        assertEquals(SettingsOpenReply.Open("cue_mode", "Cue style", "Opening Cue style."), r)
        val two = items + Item("que_mode", "Que style")
        val ask = SettingsOpenReply.of(two, SettingsOpenCommand("hue style", true), fromAssistant = false)
        assertEquals(SettingsOpenReply.Say("Did you mean Cue style or Que style?"), ask)
    }

    @Test
    fun anUnknownNameStillGetsTheOldAnswer() {
        assertEquals(SettingsOpenReply.Say("I couldn't find a setting called zebra."), SettingsOpenReply.of(items, SettingsOpenCommand("zebra", true), false))
        assertEquals(SettingsOpenReply.PassOn, SettingsOpenReply.of(items, SettingsOpenCommand("zebra", false), false))
    }

    @Test
    fun navigateFormsAreSettingRequestsToo() {
        assertEquals("cue style", SettingsOpenCommand.parse("navigate to the cue style setting")?.phrase)
        assertNull(SettingsOpenCommand.parse("navigate to the hardware store"))
    }
}

class SettingsNotNavigationTest {
    @Test
    fun aReplyAboutASettingIsNeverADestination() {
        for (said in listOf(
            "navigate to the setting assistant name", "take me to the preferences", "navigating to where I can set the assistant name and preferences",
            "take me to the cue style settings", "directions to the settings page", "navigate to where you can change the voice",
        )) {
            assertNull(said, app.wakelark.navigation.NavigationCommand.parse(said, fromAssistant = true))
            assertNull(said, app.wakelark.navigation.NavigationCommand.parse(said, fromAssistant = false))
        }
    }

    @Test
    fun realPlacesStillNavigate() {
        for (said in listOf("navigate to the hardware store", "take me to Best Buy", "directions to 12 Main Street", "navigate to Settlers Park")) {
            assertTrue(said, app.wakelark.navigation.NavigationCommand.parse(said, fromAssistant = true) != null)
        }
    }

    @Test
    fun theReplyPhrasingFromTheDeskTestOpensTheSetting() {
        val cmd = SettingsOpenCommand.parse("Navigating to where I can set the assistant name and preferences")
        assertEquals("assistant name", cmd?.phrase)
    }
}

package app.wakelark.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceChoiceTest {
    private val voices = mapOf(
        "German (Germany)" to listOf("de-de-x-nfh"),
        "English (United States)" to listOf("en-us-x-iom", "en-us-x-tpd"),
        "French (France)" to emptyList(),
    )

    @Test
    fun theDefaultComesFirstThenEachLanguageWithItsVoices() {
        val e = VoiceChoice.entries("Phone default", voices)
        assertEquals(listOf("Phone default", "English (United States)", "en-us-x-iom", "en-us-x-tpd", "German (Germany)", "de-de-x-nfh"), e.map { it.label })
        assertEquals(listOf(false, true, false, false, true, false), e.map { it.heading })
    }

    @Test
    fun aLanguageWithNoVoicesIsLeftOut() {
        assertFalse(VoiceChoice.entries("Phone default", voices).any { it.label.startsWith("French") })
    }

    @Test
    fun pickingAVoiceCarriesBothStoredValues() {
        val e = VoiceChoice.entries("Phone default", voices)
        val pick = e.first { it.voiceName == "de-de-x-nfh" }
        assertEquals("German (Germany)", pick.language)
        val default = e.first()
        assertEquals("" to "", default.language to default.voiceName)
    }

    @Test
    fun theSavedVoiceIsSelectedOrTheDefault() {
        val e = VoiceChoice.entries("Phone default", voices)
        assertEquals(0, VoiceChoice.selectedIndex(e, ""))
        assertEquals(0, VoiceChoice.selectedIndex(e, "gone-voice"))
        assertEquals(3, VoiceChoice.selectedIndex(e, "en-us-x-tpd"))
        assertTrue(!e[VoiceChoice.selectedIndex(e, "en-us-x-iom")].heading)
    }

    @Test
    fun theLineUnderTheRow() {
        assertEquals("Phone default", VoiceChoice.summary("Phone default", "", ""))
        assertEquals("Phone default", VoiceChoice.summary("Phone default", "English", ""))
        assertEquals("en-us-x-iom, English (United States)", VoiceChoice.summary("Phone default", "English (United States)", "en-us-x-iom"))
        assertEquals("en-us-x-iom", VoiceChoice.summary("Phone default", "", "en-us-x-iom"))
    }

    @Test
    fun theDefaultRowNamesTheVoiceItResolvesTo() {
        assertEquals("System default (en-us-x-abc-local)", VoiceChoice.defaultLabel("System default", "en-us-x-abc-local"))
        assertEquals("System default", VoiceChoice.defaultLabel("System default", null))
        assertEquals("System default", VoiceChoice.defaultLabel("System default", " "))
        assertEquals("System default (v1)", VoiceChoice.summary(VoiceChoice.defaultLabel("System default", "v1"), "", ""))
    }
}

package app.wakelark.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The words on screen: no em dashes, no TTS/STT jargon in labels, and the (i) texts the length the owner asked for. */
class SettingsStringsTest {
    private val xml: String by lazy {
        listOf("src/main/res/values/strings.xml", "app/src/main/res/values/strings.xml").map(::File).first { it.exists() }.readText()
    }
    private fun strings(): Map<String, String> =
        Regex("""<string name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL).findAll(xml).associate { it.groupValues[1] to it.groupValues[2] }

    @Test
    fun noEmDashesAnywhere() {
        assertFalse(xml.contains('—'))
    }

    @Test
    fun infoTextsAreThreeToFiveSentences() {
        val infos = strings().filterKeys { it.endsWith("_info") || (it.startsWith("info_") && it !in setOf("info_more_about", "info_got_it")) }
        assertTrue(infos.size >= 7)
        for ((k, v) in infos) {
            val sentences = v.split(Regex("""(?<=[.!?])\s+""")).filter { it.isNotBlank() }.size
            assertTrue("$k has $sentences sentences", sentences in 3..5)
        }
    }

    @Test
    fun theOwnerAskedForTheseAnExplanation() {
        val s = strings()
        for (k in listOf("patience_info", "interrupt_info", "cue_info", "info_location", "info_wake_clips", "info_write_mode", "wake_filter_info")) assertTrue(k, k in s)
        assertTrue(s.getValue("interrupt_info").contains("loud places", ignoreCase = true) || s.getValue("interrupt_info").contains("loud", ignoreCase = true))
        assertTrue(s.getValue("wake_filter_info").contains("Bluetooth hands-free"))
    }

    @Test
    fun settingLabelsDoNotUseTtsOrSttJargon() {
        val s = strings()
        val labels = listOf("btn_test_tts", "label_tts_voice", "label_tts_substitution_mode", "label_wake_sound", "label_tick_sound", "label_end_sound",
            "label_stt_accepted_sound", "btn_test_stt_recognition", "label_stt_test_result", "label_stt_diag_result", "settings_page_listening", "settings_page_speech",
            "label_mic_gain", "tts_mode_custom")
        for (k in labels) {
            val v = s.getValue(k)
            assertFalse("$k: $v", Regex("""\b(TTS|STT)\b""").containsMatchIn(v))
        }
    }

    @Test
    fun hubTitlesAreSentenceCase() {
        val s = strings()
        for (k in listOf("settings_page_listening", "settings_page_speech", "settings_page_phone_commands", "settings_page_privacy", "settings_page_appearance")) {
            val words = s.getValue(k).replace("&amp;", "&").split(' ').drop(1)
            assertTrue("$k: ${s.getValue(k)}", words.none { it.length > 1 && it[0].isUpperCase() && it.any(Char::isLowerCase) })
        }
    }

    @Test
    fun theGalleryCopyIsNamedForWhatItSaves() {
        assertTrue(strings().getValue("label_camera_save_copy") == "Save pictures sent to Isaac")
    }
}

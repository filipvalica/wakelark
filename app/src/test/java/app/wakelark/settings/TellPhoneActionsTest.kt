package app.wakelark.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TellPhoneActionsTest {
    private fun src(rel: String) = listOf("src/main/java/app/wakelark/$rel", "app/src/main/java/app/wakelark/$rel").map(::File).first { it.exists() }.readText()

    @Test
    fun theSettingIsOnThePrivacyPageWithAVoiceToggleAndDefaultsOn() {
        assertTrue("tell_phone_actions" in CatalogRows.keys())
        val spec = SettingVoiceSpecs.ALL.first { it.key == "tell_phone_actions" }
        assertTrue("privacy settings change only by the user's own words", spec.userOnly)
        assertTrue(src("settings/SettingsManager.kt").contains("KEY_TELL_PHONE_ACTIONS, true"))
    }

    @Test
    fun theStateSyncReadsTheSettingBeforeSendingActions() {
        assertTrue(src("state/PhoneStateSync.kt").contains("ActionLog.forState(s.isTellPhoneActions())"))
    }

    @Test
    fun everyResultStartsAnActionRecord() {
        val vs = src("service/VoiceService.kt")
        assertTrue(vs.contains("app.wakelark.state.ActionLog.start(turnBy, kind, turnWords)"))
        assertFalse("the claim site no longer records separately", vs.contains("ActionLog.start(if (directive)"))
        assertEquals(1, Regex("ActionLog\\.start\\(turnBy").findAll(vs).count())
    }
}

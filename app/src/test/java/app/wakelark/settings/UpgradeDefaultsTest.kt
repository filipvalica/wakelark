package app.wakelark.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpgradeDefaultsTest {
    @Test
    fun aFreshInstallGetsTheNewDefaults() {
        val p = UpgradeDefaults.plan(emptySet())
        assertFalse(p.upgraded); assertFalse(p.darkTheme); assertFalse(p.verboseLog)
    }

    @Test
    fun anEarlierInstallKeepsDarkAndVerboseWhenItNeverChoseOther() {
        val p = UpgradeDefaults.plan(setOf("server_url", "first_run"))
        assertTrue(p.upgraded); assertTrue(p.darkTheme); assertTrue(p.verboseLog)
    }

    @Test
    fun aSavedChoiceIsLeftAlone() {
        val p = UpgradeDefaults.plan(setOf("server_url", "key_dark_mode", "log_level"))
        assertTrue(p.upgraded); assertFalse(p.darkTheme); assertFalse(p.verboseLog)
        assertFalse(UpgradeDefaults.plan(setOf("beelink_ip", "theme_mode")).darkTheme)
    }

    @Test
    fun theStoredDarkValueResolvesToDarkNotMatchPhone() {
        val p = UpgradeDefaults.plan(setOf("gateway_token"))
        assertEquals(ThemeMode.DARK, ThemeMode.resolve(null, if (p.darkTheme) true else null))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.resolve(null, if (UpgradeDefaults.plan(emptySet()).darkTheme) true else null))
    }
}

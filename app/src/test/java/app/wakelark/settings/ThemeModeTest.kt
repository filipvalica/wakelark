package app.wakelark.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeModeTest {
    @Test
    fun anInstallThatNeverSavedTheOldSwitchFollowsThePhone() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.resolve(null, null))
    }

    @Test
    fun anInstallThatSavedItKeepsItsChoice() {
        assertEquals(ThemeMode.DARK, ThemeMode.resolve(null, true))
        assertEquals(ThemeMode.LIGHT, ThemeMode.resolve(null, false))
    }

    @Test
    fun theNewKeyWinsOverTheOldBoolean() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.resolve("system", true))
        assertEquals(ThemeMode.LIGHT, ThemeMode.resolve("light", true))
        assertEquals(ThemeMode.DARK, ThemeMode.resolve("dark", false))
    }

    @Test
    fun anUnknownValueIsIgnored() {
        assertEquals(ThemeMode.DARK, ThemeMode.resolve("sepia", true))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.resolve("", null))
    }

    @Test
    fun mapsToTheAppCompatNightModes() {
        assertEquals(-1, ThemeMode.nightMode(ThemeMode.SYSTEM))
        assertEquals(1, ThemeMode.nightMode(ThemeMode.LIGHT))
        assertEquals(2, ThemeMode.nightMode(ThemeMode.DARK))
    }

    @Test
    fun labelsAreTheOnesOnScreen() {
        assertEquals(listOf("Match phone", "Light", "Dark"), ThemeMode.entries.map { it.label })
    }
}

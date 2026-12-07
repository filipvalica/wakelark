package app.wakelark.play

import org.junit.Assert.assertEquals
import org.junit.Test

class OpenAppsChoicesTest {
    private val apps = listOf(AppEntry("spotify", "s"), AppEntry("Audible", "a"), AppEntry("Maps", "m"), AppEntry("Clock", "c"), AppEntry("Audible", "a"))

    @Test
    fun sortedAToZIgnoringCaseAndDuplicates() {
        assertEquals(listOf("Audible", "Clock", "Maps", "spotify"), OpenAppsChoices.sorted(apps).map { it.label })
    }

    @Test
    fun summary() {
        assertEquals("None", OpenAppsChoices.summary(apps, emptySet()))
        assertEquals("None", OpenAppsChoices.summary(apps, setOf("gone")))
        assertEquals("Audible", OpenAppsChoices.summary(apps, setOf("a", "gone")))
        assertEquals("Audible, Clock, spotify", OpenAppsChoices.summary(apps, setOf("s", "a", "c")))
        assertEquals("4 apps", OpenAppsChoices.summary(apps, setOf("s", "a", "c", "m")))
    }

    @Test
    fun savedKeepsChoicesForAppsNotInstalledRightNow() {
        assertEquals(setOf("a", "gone"), OpenAppsChoices.saved(apps, previous = setOf("a", "gone"), ticked = setOf("a")))
        assertEquals(setOf("gone"), OpenAppsChoices.saved(apps, previous = setOf("a", "gone"), ticked = emptySet()))
        assertEquals(setOf("m", "gone"), OpenAppsChoices.saved(apps, previous = setOf("gone"), ticked = setOf("m", "not-installed")))
    }
}

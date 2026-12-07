package app.wakelark.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

class MapsPolicyTest {
    @Test
    fun canOpenTable() {
        // sdk, overlay, foreground -> may open a screen
        val table = listOf(
            Triple(28, false, false) to true,   // before Android 10: always
            Triple(29, false, false) to false,
            Triple(29, true, false) to true,    // Android 10 to 14: the overlay exemption
            Triple(34, true, false) to true,
            Triple(34, false, false) to false,
            Triple(35, true, false) to false,   // Android 15: overlay only counts with a visible overlay
            Triple(35, false, false) to false,
            Triple(35, false, true) to true,
            Triple(34, false, true) to true,
        )
        for ((args, want) in table) assertEquals(args.toString(), want, MapsPolicy.canOpen(args.first, args.second, args.third))
    }

    @Test
    fun notificationGoesUpWheneverTheAppIsNotOnScreen() {
        assertEquals(false, MapsPolicy.alsoNotify(34, foreground = true))
        assertEquals(true, MapsPolicy.alsoNotify(34, foreground = false))
        assertEquals(true, MapsPolicy.alsoNotify(35, foreground = false))
        assertEquals(false, MapsPolicy.alsoNotify(28, foreground = false))
    }

    @Test
    fun aBoundAccessibilityServiceOpensScreensFromTheBackgroundOnEveryVersion() {
        assertEquals(true, MapsPolicy.canOpen(35, false, false, a11yBound = true))
        assertEquals(true, MapsPolicy.canOpen(36, false, false, a11yBound = true))
        assertEquals(true, MapsPolicy.canOpen(34, false, false, a11yBound = true))
        // without it, Android 15 still says no (documents the v51 17:19 and 17:26 refusals)
        assertEquals(false, MapsPolicy.canOpen(35, true, false, a11yBound = false))
        assertEquals(false, MapsPolicy.canOpen(35, true, false))
    }
}

package app.wakelark.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/** The v39 switch becomes the v40 three-way choice without changing what a user had (2026-10-29). */
class MessageSharingTest {
    @Test
    fun v39SwitchMigrates() {
        assertEquals(MessageSharing.ALWAYS, MessageSharing.fromStored(null, legacyShare = true))
        assertEquals(MessageSharing.OFF, MessageSharing.fromStored(null, legacyShare = false))
    }

    @Test
    fun storedModeWinsOverTheOldSwitch() {
        for (m in MessageSharing.entries) {
            assertEquals(m, MessageSharing.fromStored(m.stored, legacyShare = true))
            assertEquals(m, MessageSharing.fromStored(m.stored, legacyShare = false))
        }
    }

    @Test
    fun unreadableStoredValueFallsBackToTheSwitch() {
        assertEquals(MessageSharing.OFF, MessageSharing.fromStored("sometimes", legacyShare = false))
        assertEquals(MessageSharing.ALWAYS, MessageSharing.fromStored("", legacyShare = true))
    }

    @Test
    fun storedNamesAreStable() {
        // Written to prefs: renaming one would silently reset users to the old switch's value.
        assertEquals(listOf("off", "ask", "always"), MessageSharing.entries.map { it.stored })
    }
}

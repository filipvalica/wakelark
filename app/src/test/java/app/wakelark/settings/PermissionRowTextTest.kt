package app.wakelark.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionRowTextTest {
    @Test
    fun anOptionalRowDoesNotCountTowardsComplete() {
        // 7 required rows allowed, the optional one not: complete.
        val rows = List(7) { true to false } + (false to true)
        assertEquals(7 to 7, PermissionRowText.counts(rows))
        assertEquals(6 to 7, PermissionRowText.counts(List(6) { true to false } + (false to false) + (true to true)))
        assertEquals(0 to 0, PermissionRowText.counts(listOf(false to true)))
    }

    @Test
    fun summaryLine() {
        val cases = listOf(
            Triple(7, 7, "All allowed"),
            Triple(0, 7, "0 of 7 allowed"),
            Triple(3, 4, "3 of 4 allowed"),
            Triple(1, 7, "1 of 7 allowed"),
            Triple(0, 0, "All allowed"),
        )
        for ((a, t, want) in cases) assertEquals("$a of $t", want, PermissionRowText.summary(a, t))
    }

    @Test
    fun stateIsAWordNotJustAColour() {
        assertEquals("Allowed", PermissionRowText.state(true))
        assertEquals("Not allowed", PermissionRowText.state(false))
    }

    @Test
    fun buttonOnlyWhenSomethingIsNeeded() {
        assertNull(PermissionRowText.buttonLabel(allowed = true, blocked = false))
        assertNull(PermissionRowText.buttonLabel(allowed = true, blocked = true))
        assertEquals("Allow", PermissionRowText.buttonLabel(allowed = false, blocked = false))
        assertEquals("Open settings", PermissionRowText.buttonLabel(allowed = false, blocked = true))
    }

    @Test
    fun screenReaderLineSaysNameStateWhyAndWhatATapDoes() {
        val ok = PermissionRowText.description("Camera", "Take photos", true, false)
        assertEquals("Camera. Allowed. Take photos. Tap to review in settings.", ok)
        val no = PermissionRowText.description("Camera", "Take photos", false, false)
        assertEquals("Camera. Not allowed. Take photos. Tap to allow.", no)
        val blocked = PermissionRowText.description("Camera", "Take photos", false, true)
        assertTrue(blocked.contains("Android will not ask again"))
        assertTrue(blocked.endsWith("Tap to open settings."))
    }

    @Test
    fun noEmDashesInUserText() {
        val all = listOf(PermissionRowText.ALLOWED, PermissionRowText.NOT_ALLOWED, PermissionRowText.BUTTON_ALLOW,
            PermissionRowText.BUTTON_OPEN_SETTINGS, PermissionRowText.BLOCKED_NOTE, PermissionRowText.summary(2, 5))
        for (t in all) assertTrue(t, '—' !in t)
    }
}

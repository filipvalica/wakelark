package app.wakelark.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TokenMaskTest {
    @Test
    fun assistiveToolsSeeDotsNotTheToken() {
        val shown = TokenMask.forAccessibility("s3cret-token")
        assertEquals(12, shown.length)
        assertFalse(shown.contains("s3cret"))
    }

    @Test
    fun anEmptyFieldStaysEmptyAndALongOneIsCapped() {
        assertEquals("", TokenMask.forAccessibility(""))
        assertEquals("", TokenMask.forAccessibility(null))
        assertEquals(TokenMask.MAX_DOTS, TokenMask.forAccessibility("x".repeat(500)).length)
    }
}

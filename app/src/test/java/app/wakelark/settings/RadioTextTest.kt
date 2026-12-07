package app.wakelark.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class RadioTextTest {
    @Test
    fun descriptionGoesOnTheSecondLineOfTheSameButton() {
        assertEquals("Tones\nShort sounds for ready, thinking and done.", RadioText.joined("Tones", "Short sounds for ready, thinking and done."))
        assertEquals(6, RadioText.descriptionStart("Tones", "x"))
    }

    @Test
    fun noDescriptionLeavesTheLabelAlone() {
        for (d in listOf(null, "", "  ")) {
            assertEquals("Off", RadioText.joined("Off", d))
            assertEquals(-1, RadioText.descriptionStart("Off", d))
        }
    }

    @Test
    fun descriptionIsTrimmed() {
        assertEquals("Auto\nOn for a car.", RadioText.joined("Auto", "  On for a car.\n"))
    }
}

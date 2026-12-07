package app.wakelark.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CueModeTest {
    private val tones = listOf("ack_tone", "thinking_tick", "end_falling", "stt_accept_fall")
    private val silent = List(4) { CueSounds.NONE }

    @Test
    fun aSavedModeWins() {
        assertEquals(CueMode.OFF, CueMode.derive("off", spokenCues = true, rawSounds = tones))
        assertEquals(CueMode.TONES, CueMode.derive("tones", spokenCues = true, rawSounds = silent))
        assertEquals(CueMode.SPOKEN, CueMode.derive("spoken", spokenCues = false, rawSounds = tones))
    }

    @Test
    fun withoutOneItIsDerivedFromTheOldKeys() {
        assertEquals(CueMode.SPOKEN, CueMode.derive(null, spokenCues = true, rawSounds = tones))
        assertEquals(CueMode.OFF, CueMode.derive(null, spokenCues = false, rawSounds = silent))
        assertEquals(CueMode.TONES, CueMode.derive(null, spokenCues = false, rawSounds = tones))
        // One sound still on is not Off.
        assertEquals(CueMode.TONES, CueMode.derive(null, spokenCues = false, rawSounds = listOf("none", "none", "none", "stt_accept_fall")))
        // Spoken wins over silent tones: the old switch was the stronger signal.
        assertEquals(CueMode.SPOKEN, CueMode.derive(null, spokenCues = true, rawSounds = silent))
    }

    @Test
    fun anUnknownStoredValueFallsBack() {
        assertNull(CueMode.fromStored("loud"))
        assertEquals(CueMode.TONES, CueMode.derive("loud", false, tones))
    }

    @Test
    fun storedNamesAreStable() {
        assertEquals(listOf("tones", "spoken", "off"), CueMode.entries.map { it.stored })
        assertEquals("cues off", CueMode.summary(CueMode.OFF))
    }
}

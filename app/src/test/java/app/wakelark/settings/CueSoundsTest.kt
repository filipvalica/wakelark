package app.wakelark.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Saved cue choices survive the 2026-10-29 sound purge without going silent. */
class CueSoundsTest {
    /** Cues played directly by VoiceService rather than picked in Settings. */
    private val direct = setOf("lap_click", "cancel_tone", "error_tone", "done_tone")

    @Test
    fun keptChoicesAndNoneStay() {
        for (role in CueRole.entries) {
            for (opt in role.options) assertEquals(opt, CueSounds.resolve(role, opt))
        }
    }

    @Test
    fun retiredFilesFallBackToTheRoleDefault() {
        val retired = listOf(
            CueRole.WAKE to "ack_chirp_03",
            CueRole.TICK to "tick_click_02",
            CueRole.TICK to "tick_click_03",
            CueRole.END to "end_tone",
            CueRole.END to "end_chime_01",
            CueRole.STT_ACCEPTED to "stt_accept_02",
        )
        for ((role, name) in retired) assertEquals(role.default, CueSounds.resolve(role, name))
        assertEquals("end_falling", CueSounds.resolve(CueRole.END, "end_tone"))
        assertEquals("thinking_tick", CueSounds.resolve(CueRole.TICK, "tick_click_03"))
        assertEquals("stt_accept_fall", CueSounds.resolve(CueRole.STT_ACCEPTED, "stt_accept_02"))
    }

    @Test
    fun missingBlankOrOtherRolesSoundFallsBack() {
        assertEquals("ack_tone", CueSounds.resolve(CueRole.WAKE, null))
        assertEquals("ack_tone", CueSounds.resolve(CueRole.WAKE, ""))
        assertEquals("ack_tone", CueSounds.resolve(CueRole.WAKE, "end_falling"))
        assertEquals("end_falling", CueSounds.resolve(CueRole.END, "ack_tone"))
        assertEquals("thinking_tick", CueSounds.resolve(CueRole.TICK, "lap_click"))
    }

    @Test
    fun defaultsAreOffered() {
        for (role in CueRole.entries) assertTrue(role.name, role.default in role.options)
        assertEquals("none", CueRole.STT_ACCEPTED.options.first())
    }

    /** CUE-2, CUE-4: the end-of-speech tone is on for a fresh install, and the saved "none" of an existing one still wins. */
    @Test
    fun theEndOfSpeechToneIsOnByDefaultAndStillCanBeSwitchedOff() {
        assertEquals("stt_accept_fall", CueRole.STT_ACCEPTED.default)
        assertEquals("stt_accept_fall", CueSounds.resolve(CueRole.STT_ACCEPTED, null))
        assertEquals("none", CueSounds.resolve(CueRole.STT_ACCEPTED, "none"))
        assertEquals("stt_accept_01", CueSounds.resolve(CueRole.STT_ACCEPTED, "stt_accept_01"))
    }

    /** CUE-1, CUE-10: tones, not spoken words, on a fresh install. */
    @Test
    fun spokenCuesAreOffByDefault() {
        assertFalse(SettingsManager.SPOKEN_CUES_DEFAULT)
    }

    /** The cancel tone is never replaced by speech (CNF-8). */
    @Test
    fun noSpokenCancelPhrase() {
        assertFalse(app.wakelark.audio.SpokenCues.PHRASES.containsKey("cancelled"))
        assertFalse(app.wakelark.audio.SpokenCues.PHRASES.values.any { it.contains("Cancelled") })
    }

    @Test
    fun everyChoiceHasAFileInResRaw() {
        // Unit tests run with the module dir as working directory. A choice without a file
        // would fail to load and play nothing; a file without a choice is checked below.
        val raw = File("src/main/res/raw")
        val files = raw.listFiles()!!.map { it.nameWithoutExtension }.toSet()
        for (name in CueSounds.allChoices) assertTrue("$name has no file", name in files)
        assertEquals(files, CueSounds.allChoices.toSet() + direct)
    }

    /**
     * A choice with a file but no CueRes entry would have id 0: the Settings preview stays
     * silent and the service quietly plays the default instead (2026-10-29 review). R.raw ids
     * are on the unit-test classpath, so this needs no device.
     */
    @Test
    fun everyChoiceHasAResourceId() {
        for (name in CueSounds.allChoices + direct)
            assertTrue("$name has no CueRes entry", app.wakelark.audio.CueRes.id(name) != 0)
        assertEquals(0, app.wakelark.audio.CueRes.id("none"))
        assertEquals(0, app.wakelark.audio.CueRes.id("end_tone"))
    }
}

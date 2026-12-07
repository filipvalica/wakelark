package app.wakelark.wakeword

import app.wakelark.settings.AssistantName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeListenerSetupTest {
    private val default = AssistantName.DEFAULT
    private val defaultPhrase = AssistantName.wakePhrase(default)

    /** The app's rule without the asset lookup: the bundled default phrase, or "hey <name>" spelled for the name. */
    private val supports = { phrase: String, name: String ->
        phrase.trim().lowercase() == defaultPhrase.lowercase() || KwsWakeWordEngine.spellsPhrase(phrase, name)
    }

    private fun setup(phrase: String, name: String, onDeviceSwitch: Boolean = true, sensitivity: Float = 0.5f) =
        WakeListenerSetup.of("default", phrase, sensitivity, onDeviceSwitch, filter = true, assistantName = name, supports = supports)

    /** v39 review (2026-10-29): typed "Hey Max" under the default name, then renamed to Max. */
    @Test
    fun renamingToTheTypedPhraseMovesTheListenerOnDevice() {
        val before = setup("Hey Max", default)
        val after = setup("Hey Max", "Max")
        assertFalse(before.onDevice)
        assertTrue(after.onDevice)
        assertTrue(WakeListenerSetup.needsRebuild(before, after))
    }

    @Test
    fun renamingAwayFromThePhraseMovesItBackToGoogle() {
        val before = setup("Hey Max", "Max")
        val after = setup("Hey Max", "Sam")
        assertTrue(before.onDevice)
        assertFalse(after.onDevice)
        assertTrue(WakeListenerSetup.needsRebuild(before, after))
    }

    /** Both ways: a save that changes nothing that matters keeps the running listener. */
    @Test
    fun anUnchangedSaveKeepsTheListener() {
        val cases = listOf(
            setup(defaultPhrase, default),
            setup("Hey Max", "Max"),
            setup("Hey Jarvis", default),
            setup("Hey Max", "Max", onDeviceSwitch = false),
        )
        for (c in cases) assertFalse(c.toString(), WakeListenerSetup.needsRebuild(c, c.copy()))
    }

    @Test
    fun eachInputThatBuildsTheListenerTriggersARebuild() {
        val base = setup("Hey Max", "Max")
        val changed = listOf(
            base.copy(model = "other"),
            setup("Hey Nova", "Max"),
            setup("Hey Max", "Max", sensitivity = 0.7f),
            setup("Hey Max", "Max", onDeviceSwitch = false),
            base.copy(filter = false),
            // A custom phrase stays on Google either way, but the name is still part of the build.
            base.copy(assistantName = "Alex"),
        )
        for (c in changed) assertTrue(c.toString(), WakeListenerSetup.needsRebuild(base, c))
        assertTrue(WakeListenerSetup.needsRebuild(null, base))
    }

    @Test
    fun theSwitchOffAlwaysMeansGoogle() {
        assertFalse(setup(defaultPhrase, default, onDeviceSwitch = false).onDevice)
        assertTrue(setup(defaultPhrase, default).onDevice)
        assertFalse(setup("Hey Jarvis", default).onDevice)
        assertEquals(setup("Hey Max", "Max"), setup("Hey Max", "Max"))
    }
}

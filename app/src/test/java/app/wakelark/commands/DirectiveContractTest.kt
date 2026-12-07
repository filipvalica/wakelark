package app.wakelark.commands

import app.wakelark.state.StateDirective
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every `[[do: ...]]` the bridge prompts teach the assistant must be something the phone has a
 * handler for. A directive nothing handles used to be dropped without a word (11-03 14:25, "delete
 * the 7 am alarm"); the examples in the prompts are the contract, so they are read from the prompt
 * files themselves and not copied here.
 *
 * Sources: server/prompt/voice-prompt.md and server/wakelark_bridge/bridge.py (the open-source
 * bridge), and _server/voice-bridge.py when the owner's private bridge sits next to them.
 * [routes] is the one list to extend when the phone gains a handler for a new directive.
 */
class DirectiveContractTest {
    private val allOn: (PhoneCommand) -> Boolean = { true }

    /** True when some handler in VoiceService's order takes this phrase (the assistant's own directive). */
    private fun routes(phrase: String): Boolean {
        val p = phrase.trim().lowercase()
        return StateDirective.isRefresh(p) ||
            CommandClaim.startsCallFlow(p, allOn) ||
            CommandClaim.of(p, allOn, directive = true) != null ||
            PhoneData.parse(p) != null ||
            app.wakelark.ui.ModelTag.showUrl(p) != null ||
            app.wakelark.settings.SettingsOpenCommand.parse(p) != null ||
            app.wakelark.settings.SettingVoice.parse(p) != null
    }

    private fun root(): File {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null && !File(d, "server/prompt/voice-prompt.md").isFile) d = d.parentFile
        return requireNotNull(d) { "project root with server/prompt/voice-prompt.md not found from ${System.getProperty("user.dir")}" }
    }

    private val tag = Regex("""\[\[\s*do:\s*([^\]]+?)\s*\]\]""", RegexOption.IGNORE_CASE)

    /** Placeholders in a prompt example become something a person would say there. */
    private val fills = listOf(
        Regex("<name, full address>") to "the hardware store, 12 Main Street",
        Regex("<(?:their|his|her) question>") to "what is this",
        Regex("<query>") to "some jazz",
        Regex("<app>") to "Spotify",
        Regex("<url>") to "http://100.64.0.1:3939/viewer",
        Regex("<label> to <value>") to "sleep timer to 2 hours",
        Regex("<[^>]*>") to "something",
    )

    private fun examples(text: String): List<String> {
        val seen = LinkedHashMap<String, String>()
        for (m in tag.findAll(text)) {
            var phrase = m.groupValues[1].trim()
            if ("..." in phrase) continue // "[[do: ...]]" and "do not use [[do: remind ...]]" are not examples
            for ((pat, to) in fills) phrase = pat.replace(phrase, to)
            seen.putIfAbsent(phrase.lowercase(), phrase)
        }
        return seen.values.toList()
    }

    private fun sources(): List<Pair<String, String>> {
        val r = root()
        return listOf("server/prompt/voice-prompt.md", "server/wakelark_bridge/bridge.py", "_server/voice-bridge.py", "server/wakelark_bridge/phonestate.py")
            .map { File(r, it) }.filter { it.isFile }.map { it.relativeTo(r).path to it.readText() }
    }

    @Test
    fun everyDirectiveThePromptsTeachHasAHandler() {
        val unhandled = mutableListOf<String>()
        var checked = 0
        for ((file, text) in sources()) for (ex in examples(text)) {
            checked++
            if (!routes(ex)) unhandled += "$file: [[do: $ex]]"
        }
        assertTrue("only $checked directive examples found; the extractor is broken", checked >= 20)
        assertEquals("directives with no handler (they would be dropped):\n" + unhandled.joinToString("\n"), emptyList<String>(), unhandled)
    }

    @Test
    fun theOpenSourcePromptAloneTeachesEnoughToBeWorthChecking() {
        val text = File(root(), "server/prompt/voice-prompt.md").readText()
        val found = examples(text)
        for (kind in listOf("start the stopwatch", "set an alarm for 6 am", "what alarms do i have", "volume up", "flashlight on", "open spotify", "camera mode", "look at my screen")) {
            assertTrue("prompt no longer teaches '$kind'", found.any { it.equals(kind, ignoreCase = true) })
        }
    }

    @Test
    fun aPhraseNothingHandlesIsReallyReportedAsUnrouted() {
        // The negative control: without it the test above could pass because routes() accepts everything.
        for (phrase in listOf("juggle three flaming torches", "reticulate the splines", "delete the planet")) {
            assertFalse("'$phrase' should have no handler", routes(phrase))
        }
    }

    @Test
    fun theRefreshDirectiveIsHandled() {
        assertTrue(routes("refresh phone state"))
    }

    @Test
    fun placeholdersAreFilledBeforeChecking() {
        val ex = examples("""say [[do: play <query> on <app>]] or [[do: navigate to <name, full address>]] or [[do: remind ...]]""")
        assertEquals(listOf("play some jazz on Spotify", "navigate to the hardware store, 12 Main Street"), ex)
    }
}

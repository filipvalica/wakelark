package app.wakelark.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSummariesTest {
    @Test
    fun serverHostDropsSchemeAndSlash() {
        val cases = mapOf(
            "http://192.168.1.20:8091/" to "192.168.1.20:8091",
            "https://example.com" to "example.com",
            "  example.com:8091 " to "example.com:8091",
            "" to "",
        )
        for ((url, want) in cases) assertEquals(url, want, SettingsSummaries.serverHost(url))
    }

    @Test
    fun assistantLine() {
        assertEquals("Max, example.com:8091", SettingsSummaries.assistant("Max", "http://example.com:8091"))
        assertEquals("Max, no server yet", SettingsSummaries.assistant("Max", ""))
    }

    @Test
    fun assistantLineNamesServerReminders() {
        val server = app.wakelark.timers.ReminderDelivery.SERVER
        assertEquals("Max, example.com:8091, reminders by server", SettingsSummaries.assistant("Max", "http://example.com:8091", server))
        assertEquals("Max, example.com:8091", SettingsSummaries.assistant("Max", "http://example.com:8091", app.wakelark.timers.ReminderDelivery.PHONE))
    }

    @Test
    fun valueLinesAreStatusNotDescription() {
        assertEquals("\"Hey Max\", on-device listener", SettingsSummaries.wake("Hey Max", true))
        assertEquals("\"Hey Max\", Google speech recognition", SettingsSummaries.wake("Hey Max", false))
        assertEquals("Patience normal, interrupting auto", SettingsSummaries.listening(Patience.NORMAL, InterruptMode.AUTO))
        assertEquals("Patience custom, wake word only", SettingsSummaries.listening(null, InterruptMode.WAKE))
        assertEquals("Patience quick, no interrupting", SettingsSummaries.listening(Patience.QUICK, InterruptMode.OFF))
        assertEquals("Tone cues, speed 1.0x, phone voice", SettingsSummaries.speech(CueMode.TONES, 1.0f, false))
        assertEquals("Spoken cues, speed 1.2x, chosen voice", SettingsSummaries.speech(CueMode.SPOKEN, 1.2f, true))
        assertEquals("Cues off, speed 1.0x, phone voice", SettingsSummaries.speech(CueMode.OFF, 1.0f, false))
        assertEquals("Read aloud on", SettingsSummaries.messages(true))
        assertEquals("Read aloud off", SettingsSummaries.messages(false))
        assertEquals("Messages off, location off, uploads off", SettingsSummaries.privacy(MessageSharing.OFF, false, false))
        assertEquals("Notes ask first, texts need a yes", SettingsSummaries.confirmations(false, false))
        assertEquals("Notes save at once, texts send after a countdown", SettingsSummaries.confirmations(true, true))
        assertEquals("Messages when I ask, location on, uploads on", SettingsSummaries.privacy(MessageSharing.ASK, true, true))
        assertEquals("Messages always, location off, uploads off", SettingsSummaries.privacy(MessageSharing.ALWAYS, false, false))
        assertEquals("All 9 on, watch normal", SettingsSummaries.phoneCommands(9, 9))
        assertEquals("7 of 9 on, watch quiet", SettingsSummaries.phoneCommands(7, 9, watch = "quiet"))
        assertEquals("Normal logging", SettingsSummaries.diagnostics("Normal"))
        assertEquals("Version 1.10.2", SettingsSummaries.about("1.10.2"))
    }

    @Test
    fun voiceButtonLineSaysWhatToDo() {
        assertEquals("Ready. Tap to test the button.", SettingsSummaries.voiceButton(true, true))
        assertEquals("Not the phone's assistant app yet. Tap to fix.", SettingsSummaries.voiceButton(false, true))
        assertEquals("Not the phone's assistant app yet. Tap to fix.", SettingsSummaries.voiceButton(false, false))
        assertEquals("Switched off under Advanced. Tap to test anyway.", SettingsSummaries.voiceButton(true, false))
    }

    @Test
    fun appearanceNamesTheThemeAndAccent() {
        assertEquals("Match phone, blue", SettingsSummaries.appearance(ThemeMode.SYSTEM, "#1565C0"))
        assertEquals("Dark, blue", SettingsSummaries.appearance(ThemeMode.DARK, "#1565C0"))
        assertEquals("Light, teal", SettingsSummaries.appearance(ThemeMode.LIGHT, "#00838f"))
        assertEquals("Light, orange", SettingsSummaries.appearance(ThemeMode.LIGHT, "#123456"))
        assertEquals(SettingsManager.ACCENT_COLOR_PRESETS.size, SettingsSummaries.ACCENT_NAMES.size)
    }

    @Test
    fun everyLineFitsOnOneLineOfAPhone() {
        val longest = listOf(
            SettingsSummaries.assistant("A Name Of Three", "https://a-fairly-long-host.example.com:8091"),
            SettingsSummaries.phoneCommands(11, 13, watch = "quiet"),
            SettingsSummaries.speech(CueMode.SPOKEN, 1.2f, true),
            SettingsSummaries.privacy(MessageSharing.ASK, true, true),
            SettingsSummaries.wake("Hey A Name Of Three", false),
        )
        // The row ellipsizes; the lines are still kept short enough to read before they are cut.
        for (l in longest) assertTrue(l, l.length <= 70)
        for (l in longest) assertTrue(l, '—' !in l)
    }

    @Test
    fun privacyNamesTheFourLocationChoices() {
        assertEquals("Messages off, location when needed, uploads off", SettingsSummaries.privacy(MessageSharing.OFF, app.wakelark.location.LocationMode.SEND, false))
        assertEquals("Messages off, location asks first, uploads off", SettingsSummaries.privacy(MessageSharing.OFF, app.wakelark.location.LocationMode.ASK, false))
        assertEquals("Messages off, location off, uploads off", SettingsSummaries.privacy(MessageSharing.OFF, app.wakelark.location.LocationMode.NONE, false))
        assertEquals("Messages when I ask, location fixed place, uploads on", SettingsSummaries.privacy(MessageSharing.ASK, app.wakelark.location.LocationMode.FIXED, true))
    }

    @Test
    fun diagnosticsNamesTheRecognizerWhenKnown() {
        assertEquals("Normal logging, Speech recognizer: Google", SettingsSummaries.diagnostics("Normal", "Speech recognizer: Google"))
        assertEquals("Normal logging", SettingsSummaries.diagnostics("Normal", ""))
    }

    private fun access(a: Boolean = true, t: Boolean = true, s: Boolean = true, c: Boolean = false, m: MessageSharing = MessageSharing.OFF) =
        SettingsSummaries.privacyAccess(a, t, s, c, m)

    @Test
    fun privacyAccessDefaults() {
        val (seen, hidden) = access()
        assertEquals(listOf(SettingsSummaries.Access.ACTIONS, SettingsSummaries.Access.ALARMS_TIMERS, SettingsSummaries.Access.SETTINGS, SettingsSummaries.Access.ALERTS), seen)
        assertEquals(listOf(SettingsSummaries.Access.CONTACTS, SettingsSummaries.Access.MESSAGES), hidden)
    }

    @Test
    fun privacyAccessEverythingOnAndEverythingOff() {
        assertTrue(access(c = true, m = MessageSharing.ALWAYS).second.isEmpty())
        assertTrue(access(c = true, m = MessageSharing.ASK).first.contains(SettingsSummaries.Access.MESSAGES))
        val (seen, hidden) = access(a = false, t = false, s = false)
        assertEquals(listOf(SettingsSummaries.Access.ALERTS), seen)
        assertEquals(5, hidden.size)
    }
}

package app.wakelark.settings

import app.wakelark.settings.SettingVoice.Outcome
import app.wakelark.settings.SettingVoice.Said
import app.wakelark.settings.SettingVoice.Value
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingVoiceTest {
    private val specs = SettingVoiceSpecs.ALL
    private val labels = mapOf("sleep_timer" to "Sleep timer", "cue_mode" to "Cue style", "reply_window" to "Reply window", "keep_listening" to "Keep listening after replies", "server_address" to "Server address")

    private fun decide(said: String, fromAssistant: Boolean = false): Outcome {
        val p = SettingVoice.parse(said) ?: return Outcome.PassOn
        return SettingVoice.decide(specs, labels, p, fromAssistant)
    }

    private fun set(said: String): Pair<String, Value> {
        val o = decide(said)
        assertTrue("$said -> $o", o is Outcome.Set)
        o as Outcome.Set
        return o.spec.key to o.value
    }

    private fun amount(said: String) = (set(said).second as Value.Amount).v

    @Test fun sleepTimerInHoursMinutesAndWords() {
        assertEquals("sleep_timer" to Value.Amount(120.0, 0), set("set sleep timer to 2 hours"))
        assertEquals(90.0, amount("set the sleep timer for an hour and a half"), 0.0)
        assertEquals(45.0, amount("change sleep timer to forty five minutes"), 0.0)
        assertEquals(60.0, amount("Hey Isaac, can you set a sleep timer for 1 hour please"), 0.0)
        assertEquals(1440.0, amount("set the sleep timer to the maximum"), 0.0)
    }

    @Test fun outOfRangeIsClampedAndSaidSo() {
        val (_, v) = set("set sleep timer to 30 hours")
        assertEquals(Value.Amount(1440.0, 1), v)
        val spec = specs.first { it.key == "sleep_timer" }
        assertEquals("Sleep timer is now 24 hours, the most it goes.", SettingVoice.line(spec, labels, v, already = false))
        assertEquals(Value.Amount(15.0, -1), set("set sleep timer to 5 minutes").second)
    }

    @Test fun valuesSnapToTheSliderStep() {
        assertEquals(15.0, amount("set the reply window to 17 seconds"), 0.0)
        assertEquals(1.2, amount("set speech speed to 1.23"), 0.0)
        assertEquals(70.0, amount("set cue volume to 70%"), 0.0)
        assertEquals(70.0, amount("set cue volume to 70 percent"), 0.0)
        assertEquals(2.5, amount("set send wait to 2.5 seconds"), 0.0)
    }

    @Test fun switchesInEveryWordOrder() {
        assertEquals("keep_listening" to Value.On(false), set("turn off keep listening"))
        assertEquals("keep_listening" to Value.On(true), set("turn keep listening on"))
        assertEquals("markdown" to Value.On(false), set("disable markdown"))
        assertEquals("read_aloud" to Value.On(true), set("set read messages aloud to on"))
    }

    @Test fun choices() {
        assertEquals("spoken", (set("set cue style to spoken").second as Value.Pick).option.id)
        assertEquals("24h", (set("change the time format to twenty four hour").second as Value.Pick).option.id)
        assertEquals("relaxed", (set("set patience to relaxed").second as Value.Pick).option.id)
        assertEquals("off", (set("turn off cues").second as Value.Pick).option.id)
        assertEquals("tones", (set("turn on cues").second as Value.Pick).option.id)
    }

    /** The same words with a number go to the seconds slider, with on or off to the switch. */
    @Test fun theValueChoosesBetweenTwoSettingsOfTheSameName() {
        assertEquals("keep_listening_seconds" to Value.Amount(10.0, 0), set("set keep listening to 10 seconds"))
        assertEquals("keep_listening", set("set keep listening to off").first)
    }

    @Test fun phoneCommandsNeedTheWordCommand() {
        assertEquals("command_flashlight" to Value.On(false), set("turn off the flashlight command"))
        assertEquals(Outcome.PassOn, decide("turn on the flashlight"))
        assertEquals(Outcome.PassOn, decide("turn off the timers"))
    }

    /** QA 2026-11-18: with the real catalog labels ("Alarms", "Timers", "Volume"...), a command row's label must not name it. */
    @Test fun commandRowLabelsDoNotSwallowPhoneCommands() {
        val real = labels + mapOf("command_alarms" to "Alarms", "command_timers" to "Timers", "command_volume" to "Volume", "command_flashlight" to "Flashlight")
        for (s in listOf("set an alarm for 2 pm tomorrow", "set a timer", "set the volume to five", "turn on the flashlight")) {
            val p = SettingVoice.parse(s) ?: continue
            assertEquals(s, Outcome.PassOn, SettingVoice.decide(specs, real, p, false))
        }
    }

    /** v73 (emulator, 2026-11-21): a phone command from the assistant ([[do: set an alarm for 7 am]]) was answered "I can't change that setting". */
    @Test fun phoneCommandsFromTheAssistantPassOn() {
        val real = labels + mapOf("command_alarms" to "Alarms", "command_timers" to "Timers", "command_volume" to "Volume")
        for (s in listOf("set an alarm for 7 am tomorrow", "set an alarm for 3:59 pm", "set a timer for 5 minutes", "set the volume to 5")) {
            val p = SettingVoice.parse(s) ?: continue
            assertEquals(s, Outcome.PassOn, SettingVoice.decide(specs, real, p, true))
        }
        // A setting the phone does not have still gets the setting answer, not the generic fallback (emu-smoke form).
        assertTrue(SettingVoice.decide(specs, real, SettingVoice.parse("set something to something")!!, true) is Outcome.Say)
    }

    /** Phrasings that belong to other commands are never claimed here. */
    @Test fun otherCommandsPassOn() {
        for (s in listOf(
            "set a timer for 5 minutes", "set a timer for 10 minutes for the pasta", "set an alarm for 7 am", "set the volume to 5",
            "turn the volume up", "set a reminder for 5 pm to call Sam", "turn on do not disturb", "turn off wifi", "turn off the alarm",
            "set a countdown for 30 seconds", "make replies longer", "turn off voice mode", "what is my sleep timer",
        )) assertEquals(s, Outcome.PassOn, decide(s))
    }

    @Test fun aNamedSettingWithAValueItDoesNotTakeSaysWhatItTakes() {
        assertEquals(Outcome.Say("Cue style takes Tones, Spoken or Off."), decide("set cue style to purple"))
        assertEquals(Outcome.Say("Sleep timer takes 15 minutes to 24 hours."), decide("set sleep timer to loud"))
    }

    @Test fun privacyAndConfirmationSettingsIgnoreTheAssistant() {
        val o = decide("set message sharing to always", fromAssistant = true)
        assertTrue(o is Outcome.Say)
        assertTrue(decide("set message sharing to always") is Outcome.Set)
        assertTrue(decide("set sleep timer to 2 hours", fromAssistant = true) is Outcome.Set)
        assertEquals(Outcome.Say("I can't change that setting by voice. It can be changed in Settings."), decide("set the server address to example dot com", fromAssistant = true))
    }

    @Test fun closeSpellingsFromTheRecognizer() {
        assertEquals("sleep_timer", set("set sleep timers to 2 hours").first)
        assertEquals("cue_mode", set("set queue style to spoken").first)
    }

    @Test fun parseShapes() {
        assertEquals(Said.Private("car", false), SettingVoice.parse("mark the car as not private"))
        assertEquals(Said.Private("earbuds", true), SettingVoice.parse("make my earbuds private"))
        assertEquals(Said.To("sleep timer", "2 hours"), SettingVoice.parse("set the sleep timer to 2 hours"))
        assertNull(SettingVoice.parse("what time is it"))
    }

    private val devices = listOf(
        SettingVoice.DeviceRef("uconnect", "Uconnect", "Car", connected = false),
        SettingVoice.DeviceRef("example-buds", "Example Buds Pro", "Bluetooth", connected = true),
        SettingVoice.DeviceRef("poly", "Poly Voyager", "Bluetooth", connected = false),
    )

    @Test fun devicesByNameKindOrThisOne() {
        assertEquals("uconnect", (SettingVoice.device("the car", devices) as SettingVoice.DevicePick.One).device.id)
        assertEquals("uconnect", (SettingVoice.device("uconnect", devices) as SettingVoice.DevicePick.One).device.id)
        assertEquals("example-buds", (SettingVoice.device("this device", devices) as SettingVoice.DevicePick.One).device.id)
        assertEquals("poly", (SettingVoice.device("poly", devices) as SettingVoice.DevicePick.One).device.id)
        assertEquals(SettingVoice.DevicePick.Say("The phone's own speaker is never private."), SettingVoice.device("the phone", devices))
        assertTrue((SettingVoice.device("the kitchen speaker", devices) as SettingVoice.DevicePick.Say).line.startsWith("I don't know a device called"))
    }

    @Test fun confirmationLines() {
        val spec = specs.first { it.key == "keep_listening" }
        assertEquals("Keep listening after replies is now off.", SettingVoice.line(spec, labels, Value.On(false), already = false))
        assertEquals("Keep listening after replies is already on.", SettingVoice.line(spec, labels, Value.On(true), already = true))
        assertEquals("Uconnect is no longer private. Messages stay a silent notification there.", SettingVoice.privateLine("Uconnect", on = false, already = false))
    }

    @Test fun specKeysAreUnique() {
        val keys = specs.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(keys.all { it.isNotBlank() })
    }

    // -- v67: app lists, colour, text mode, and every row accounted for --

    private val seen = mapOf("org.telegram.messenger" to "Telegram", "com.whatsapp" to "WhatsApp", "com.google.android.apps.messaging" to "Messages")

    private fun app(said: String, stored: Set<String> = emptySet(), fromAssistant: Boolean = false): SettingVoice.AppOutcome {
        val p = SettingVoice.parse(said)
        assertTrue("$said -> $p", p is Said.AppSwitch)
        return SettingVoice.appSwitch(p as Said.AppSwitch, seen, stored, fromAssistant)
    }

    @Test fun removeTelegramFromTheAppsThatAreRead() {
        // 2026-11-17 17:50, as transcribed: "choose which apps are red remove telegram from that list" became this request.
        for (said in listOf("remove Telegram from the apps that are read", "remove telegram from choose which apps are red",
                "take Telegram off the list of apps that are read aloud", "stop reading Telegram messages", "don't read messages from Telegram")) {
            val o = app(said)
            assertTrue("$said -> $o", o is SettingVoice.AppOutcome.Change)
            o as SettingVoice.AppOutcome.Change
            assertEquals(setOf("org.telegram.messenger"), o.next)
            assertEquals("Telegram messages are no longer read aloud.", o.line)
        }
    }

    @Test fun readingAnAppAgainIsTheUsersOwnCall() {
        val back = app("start reading Telegram messages again", stored = setOf("org.telegram.messenger")) as SettingVoice.AppOutcome.Change
        assertEquals(emptySet<String>(), back.next)
        assertTrue(app("add Telegram to the apps that are read", setOf("org.telegram.messenger"), fromAssistant = true) is SettingVoice.AppOutcome.Say)
        // Narrowing may come from the assistant's tag.
        assertTrue(app("remove Telegram from the apps that are read", fromAssistant = true) is SettingVoice.AppOutcome.Change)
        assertTrue((app("stop reading Telegram messages", setOf("org.telegram.messenger")) as SettingVoice.AppOutcome.Change).already)
    }

    @Test fun anUnknownAppPassesOnUnlessTheListWasNamed() {
        assertEquals(SettingVoice.AppOutcome.PassOn, app("stop reading the long messages"))
        val o = app("remove Signal from the apps that are read")
        assertTrue(o is SettingVoice.AppOutcome.Say && o.line.contains("Telegram"))
        assertNull(SettingVoice.parse("read my Telegram messages"))  // a request to read now, not a setting
    }

    @Test fun theAssistantMayOpenAnAppOnlyWhenTheUserSaysSo() {
        val apps = mapOf("com.spotify.music" to "Spotify")
        val on = SettingVoice.parse("let Isaac open Spotify") as Said.AppSwitch
        assertEquals(setOf("com.spotify.music"), (SettingVoice.appSwitch(on, apps, emptySet(), false) as SettingVoice.AppOutcome.Change).next)
        assertTrue(SettingVoice.appSwitch(on, apps, emptySet(), fromAssistant = true) is SettingVoice.AppOutcome.Say)
        val off = SettingVoice.parse("don't let Isaac open Spotify") as Said.AppSwitch
        assertEquals(emptySet<String>(), (SettingVoice.appSwitch(off, apps, setOf("com.spotify.music"), true) as SettingVoice.AppOutcome.Change).next)
    }

    @Test fun accentColourAndTextReadingMode() {
        assertEquals("accent_color" to Value.Pick(SettingVoice.Option(SettingsManager.ACCENT_COLOR_PRESETS[1], "Blue", listOf("blue"))), set("set the accent colour to blue"))
        assertEquals(SettingsManager.TTS_MODE_NONE.toString(), (set("set text reading mode to plain text").second as Value.Pick).option.id)
    }

    @Test fun everySettingsRowIsVoiceSettableOrHasAReason() {
        val rows = CatalogRows.keys()
        assertTrue(rows.size > 40)
        val covered = specs.map { it.key }.toSet() + "music_app" + SettingVoiceSpecs.NOT_BY_VOICE.keys + SettingVoiceSpecs.OWN_COMMAND.keys
        assertEquals("rows with no voice entry and no reason", emptySet<String>(), rows - covered)
    }
}

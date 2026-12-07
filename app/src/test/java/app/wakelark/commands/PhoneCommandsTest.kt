package app.wakelark.commands

import app.wakelark.camera.CameraModeCommand
import app.wakelark.media.MediaCommand
import app.wakelark.service.ReplyHold
import app.wakelark.service.ReplySeek
import app.wakelark.texts.TextReplyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

class PhoneCommandsTest {
    private val allOn: (PhoneCommand) -> Boolean = { true }
    private val noon = LocalTime.NOON

    private fun claim(text: String, on: (PhoneCommand) -> Boolean = allOn, cameraActive: Boolean = false, cameraOpen: Boolean = false) =
        CommandClaim.of(text.lowercase(), on, cameraActive, cameraOpen, noon)

    private fun offOnly(c: PhoneCommand): (PhoneCommand) -> Boolean = CommandClaim.switches(setOf(c), directive = false)

    /** Commands that VoiceService routes through [CommandClaim.of]; the rest start inside a flow. */
    private val routed = setOf(
        PhoneCommand.TIMERS, PhoneCommand.REMINDERS, PhoneCommand.STOPWATCH, PhoneCommand.CALENDAR, PhoneCommand.PHOTO, PhoneCommand.SCREENSHOT, PhoneCommand.CAMERA_MODE, PhoneCommand.MEDIA,
        PhoneCommand.PARKING, PhoneCommand.NAVIGATION, PhoneCommand.NEARBY, PhoneCommand.HELP, PhoneCommand.STOP,
        PhoneCommand.OPEN_APP,
    )

    @Test
    fun everyRoutedExampleIsCaughtByItsOwnCommand() {
        // The registry is what Settings, Help and "what can I say?" show: an example the phone
        // does not actually catch would teach a phrase that silently goes to the assistant.
        for (c in PhoneCommand.entries.filter { it in routed }) for (ex in c.examples) {
            val camera = c == PhoneCommand.CAMERA_MODE
            assertEquals("\"$ex\"", c, claim(ex, cameraActive = camera, cameraOpen = camera)?.command)
        }
    }

    @Test
    fun flowExamplesAreCaughtByTheirFlows() {
        for (ex in PhoneCommand.CALLS.examples) assertTrue(ex, CommandClaim.startsCallFlow(ex.lowercase(), allOn))
        assertTrue(CommandClaim.startsCallFlow("text sam saying on my way", allOn))
        for (ex in PhoneCommand.REPLY_CONTROLS.examples) {
            assertTrue(ex, ReplySeek.parse(ex) != null || ReplyHold.parse(ex) != null)
        }
        for (ex in PhoneCommand.TEXTS.examples.filter { !it.startsWith("Text ") }) {
            val flow = TextReplyFlow { _, _ -> true }
            flow.add(TextReplyFlow.IncomingText("k1", "Messages", "Alex", "On my way"))
            flow.announceNext()
            flow.handle("no")
            flow.add(TextReplyFlow.IncomingText("k2", "Messages", "Sam", "Running late"))
            assertNotEquals(ex, TextReplyFlow.Step.NotMine, flow.handle(ex))
        }
    }

    @Test
    fun aSwitchedOffCommandFallsThroughToTheAssistant() {
        val table = listOf(
            "set a timer for 5 minutes" to PhoneCommand.TIMERS,
            "remind me at 5 pm to call sam" to PhoneCommand.REMINDERS,
            "what reminders do i have" to PhoneCommand.REMINDERS,
            "start the stopwatch" to PhoneCommand.STOPWATCH,
            "take a photo" to PhoneCommand.PHOTO,
            "camera mode" to PhoneCommand.CAMERA_MODE,
            "pause" to PhoneCommand.MEDIA,
            "skip" to PhoneCommand.MEDIA,
            "remember where i parked" to PhoneCommand.PARKING,
            "parking expires in 2 hours" to PhoneCommand.PARKING,
            "navigate to the hardware store" to PhoneCommand.NAVIGATION,
            "take me home" to PhoneCommand.NAVIGATION,
            "play queen on spotify" to PhoneCommand.MEDIA,
            "open spotify" to PhoneCommand.OPEN_APP,
        )
        for ((text, c) in table) {
            assertEquals("$text, on", c, claim(text)?.command)
            assertNull("$text, ${c.id} off", claim(text, offOnly(c)))
        }
    }

    @Test
    fun parkingOffDoesNotTurnItsWordsIntoATimerOrDirections() {
        assertNull(claim("parking expires in 2 hours", offOnly(PhoneCommand.PARKING)))
        assertNull(claim("take me to my car", offOnly(PhoneCommand.PARKING)))
    }

    @Test
    fun theWaysOutAlwaysWork() {
        // Media off must not take "cancel" with it, and camera mode off must still close the camera.
        assertEquals(CommandClaim.Media(MediaCommand.STOP_LISTENING), claim("cancel", offOnly(PhoneCommand.MEDIA)))
        assertEquals(CommandClaim.Camera(CameraModeCommand.LEAVE), claim("stop camera", offOnly(PhoneCommand.CAMERA_MODE), cameraOpen = true))
        assertEquals(CommandClaim.Help, claim("what can i say", CommandClaim.switches(PhoneCommand.entries.toSet(), false)))
    }

    @Test
    fun aDirectiveCannotSendTheScreenWhileTheScreenshotSwitchIsOff() {
        val off = setOf(PhoneCommand.SCREENSHOT)
        assertNull(CommandClaim.of("look at my screen", CommandClaim.switches(off, directive = true), now = noon, directive = true))
        assertEquals(PhoneCommand.SCREENSHOT, CommandClaim.of("look at my screen", CommandClaim.switches(emptySet(), directive = true), now = noon, directive = true)?.command)
        // Other switches are still passed by a directive.
        assertEquals(PhoneCommand.TIMERS, CommandClaim.of("delete all timers and stopwatches", CommandClaim.switches(emptySet(), directive = true), now = noon, directive = true)?.command)
        assertEquals(PhoneCommand.STOPWATCH, CommandClaim.of("delete the stopwatch", CommandClaim.switches(emptySet(), directive = true), now = noon, directive = true)?.command)
        assertEquals(PhoneCommand.STOPWATCH, CommandClaim.of("start the stopwatch", CommandClaim.switches(setOf(PhoneCommand.STOPWATCH, PhoneCommand.SCREENSHOT), directive = true), now = noon, directive = true)?.command)
    }

    @Test
    fun theAssistantsDirectivesPassEverySwitch() {
        val off = PhoneCommand.entries.toSet()
        val on = CommandClaim.switches(off, directive = true)
        assertEquals(PhoneCommand.STOPWATCH, claim("start the stopwatch", on)?.command)
        assertNull(claim("start the stopwatch", CommandClaim.switches(off, directive = false)))
    }

    @Test
    fun callFlowRespectsTheSwitches() {
        assertFalse(CommandClaim.startsCallFlow("call alex", offOnly(PhoneCommand.CALLS)))
        assertTrue(CommandClaim.startsCallFlow("call alex", offOnly(PhoneCommand.TEXTS)))
        // A text never goes down the call path because calls happen to be on.
        assertFalse(CommandClaim.startsCallFlow("text sam saying on my way", offOnly(PhoneCommand.TEXTS)))
        assertTrue(CommandClaim.startsCallFlow("text sam saying on my way", offOnly(PhoneCommand.CALLS)))
        assertFalse(CommandClaim.startsCallFlow("what time is it", allOn))
    }

    @Test
    fun timerKeepsItsPlaceBeforeMedia() {
        // "Stop" is a timer Dismiss first; VoiceService re-claims without timers when nothing rings.
        assertEquals(PhoneCommand.TIMERS, claim("stop")?.command)
        assertNull(claim("stop", { it != PhoneCommand.TIMERS }))
    }

    @Test
    fun storedSwitchesRoundTripAndIgnoreJunk() {
        val off = setOf(PhoneCommand.CALLS, PhoneCommand.MEDIA)
        assertEquals("media,calls", PhoneCommand.store(off))
        assertEquals(off, PhoneCommand.offFrom("media,calls"))
        assertEquals(setOf(PhoneCommand.CALLS), PhoneCommand.offFrom(" calls , gone, help,stop,"))
        assertEquals(emptySet<PhoneCommand>(), PhoneCommand.offFrom(null))
        assertEquals("", PhoneCommand.store(setOf(PhoneCommand.HELP)))
    }

    @Test
    fun playByNameAndOpenAnApp() {
        assertEquals(CommandClaim.Play(app.wakelark.play.PlayCommand("queen", "spotify")), claim("play queen on spotify"))
        assertEquals(PhoneCommand.OPEN_APP, claim("open spotify")?.command)
        // Plain media words keep the media keys, switch or no switch.
        for (s in listOf("play", "resume", "play music", "pause", "skip", "play the next song")) assertEquals(s, PhoneCommand.MEDIA, claim(s)?.command)
        // The older commands keep their words: a timer, the stopwatch, directions, a call.
        assertEquals(PhoneCommand.STOPWATCH, claim("start the stopwatch")?.command)
        assertEquals(PhoneCommand.TIMERS, claim("set a timer for 5 minutes")?.command)
        assertEquals(PhoneCommand.NAVIGATION, claim("take me to the library")?.command)
        assertNull(claim("open settings"))
        assertNull(claim("what is a good music app"))
        assertNull(claim("play is a word"))
        assertNull(claim("start the dishwasher"))
    }

    @Test
    fun playAndOpenFollowTheirSwitches() {
        // One switch since v61: "Music and audio" covers play by name and plain play and pause.
        assertNull(claim("play queen on spotify", offOnly(PhoneCommand.MEDIA)))
        assertNull(claim("play", offOnly(PhoneCommand.MEDIA)))
        assertNull(claim("open spotify", offOnly(PhoneCommand.OPEN_APP)))
        // The assistant's own [[do: ...]] passes both switches.
        val directive = CommandClaim.switches(setOf(PhoneCommand.MEDIA, PhoneCommand.OPEN_APP), directive = true)
        assertEquals(PhoneCommand.MEDIA, CommandClaim.of("play queen on spotify", directive, now = noon, directive = true)?.command)
        assertEquals(PhoneCommand.OPEN_APP, CommandClaim.of("open spotify", directive, now = noon, directive = true)?.command)
        // A stored "play" from before v61 is ignored, so play by name follows the music switch.
        assertEquals(setOf(PhoneCommand.OPEN_APP), PhoneCommand.offFrom("play,open_app"))
    }

    @Test
    fun idsAreUniqueAndStable() {
        assertEquals(PhoneCommand.entries.size, PhoneCommand.entries.map { it.id }.toSet().size)
        // Stored in Settings: a rename would silently switch a user's choice back on.
        assertEquals(
            listOf("timers", "stopwatch", "reminders", "calendar", "photo", "screenshot", "camera_mode", "media", "calls", "texts", "open_app", "reply_controls", "parking", "alarms", "volume", "flashlight", "navigation", "nearby", "help", "stop"),
            PhoneCommand.entries.map { it.id },
        )
    }

    @Test
    fun spokenSummaryIsOneSentenceThenThePointer() {
        val all = PhoneCommand.spokenSummary(emptySet())
        assertTrue(all, all.endsWith("The full list is on screen."))
        assertEquals(2, all.split(". ").size)
        assertTrue(all.contains("timers, the stopwatch,"))
        assertTrue(all.contains(", and nearby searches itself"))
        val fewer = PhoneCommand.spokenSummary(setOf(PhoneCommand.CALLS, PhoneCommand.TEXTS))
        assertFalse(fewer.contains("calls"))
        assertFalse(fewer.contains("texts"))
        val none = PhoneCommand.spokenSummary(PhoneCommand.entries.toSet())
        assertTrue(none.startsWith("Every phone command is turned off"))
    }

    @Test
    fun helpTextListsWhatIsOnAndNamesWhatIsOff() {
        val md = PhoneCommand.helpText(setOf(PhoneCommand.CALLS))
        assertTrue(md.contains("**Timers**"))
        assertTrue(md.contains("- \"Set a timer for 20 minutes for the pasta\""))
        assertFalse(md.contains("**Calls**"))
        assertTrue(md.contains("(these go to the assistant): Calls."))
        val plain = PhoneCommand.helpText(emptySet(), markdown = false)
        assertFalse(plain.contains("**"))
        assertTrue(plain.contains("Parking: "))
        assertFalse(plain.contains("Turned off"))
    }

    @Test
    fun noEmDashesOrNamesInUserFacingText() {
        for (c in PhoneCommand.entries) for (s in listOf(c.title, c.description, c.spoken) + c.examples) {
            assertFalse(s, s.contains('\u2014'))
            assertFalse(s, s.contains("Isaac"))
        }
    }

    @Test
    fun nearbyIsThePhonesWhileLocationIsNotShared() {
        assertEquals(PhoneCommand.NEARBY, claim("nearest gas station")?.command)
        assertEquals(PhoneCommand.NEARBY, claim("take me to the nearest gas station")?.command)
        assertEquals(PhoneCommand.NEARBY, claim("find a pharmacy near me")?.command)
    }

    @Test
    fun withLocationSharedNearbyWordsGoToTheAssistantAndNavigationDoesNotTakeThem() {
        for (said in listOf("nearest gas station", "take me to the nearest gas station", "navigate to the closest pharmacy", "find a pharmacy near me")) {
            assertNull(said, CommandClaim.of(said, allOn, now = noon, shareLocation = true))
        }
        // Ordinary navigation is untouched by the setting.
        assertEquals(PhoneCommand.NAVIGATION, CommandClaim.of("navigate to the hardware store", allOn, now = noon, shareLocation = true)?.command)
    }

    @Test
    fun withTheToggleOnButNoFreshFixThePhoneSearchesMapsItself() {
        // VoiceService passes shareLocation = toggle && fresh fix, so no fix means false here.
        for (said in listOf("nearest gas station", "find a pharmacy near me")) {
            assertEquals(said, PhoneCommand.NEARBY, CommandClaim.of(said, allOn, now = noon, shareLocation = false)?.command)
        }
    }

    @Test
    fun withTheNearbySwitchOffNearbyWordsAlsoGoToTheAssistant() {
        assertNull(claim("nearest gas station", offOnly(PhoneCommand.NEARBY)))
        assertNull(claim("take me to the nearest gas station", offOnly(PhoneCommand.NEARBY)))
    }

    @Test
    fun anAssistantNavigateDirectiveWithAFullAddressRunsAndReplacesTheRoute() {
        val said = "navigate to Shell Station, 1234 Example Freeway Suite 100, Springfield, TX 77000"
        val c = CommandClaim.of(said.lowercase(), CommandClaim.switches(emptySet(), directive = true), now = noon, shareLocation = true, directive = true)
        assertEquals(PhoneCommand.NAVIGATION, c?.command)
        assertEquals("shell station 1234 example freeway suite 100 springfield tx 77000", (c as CommandClaim.Navigate).cmd.place)
        // The same long sentence spoken by a person is not a destination.
        val long = "navigate to ".plus((1..20).joinToString(" ") { "word$it" })
        assertNull(CommandClaim.of(long, allOn, now = noon))
    }
}

package app.wakelark.commands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

/** v47: alarms, volume and flashlight in the phone's command routing. */
class PhoneControlsClaimTest {
    private val allOn: (PhoneCommand) -> Boolean = { true }
    private fun claim(text: String, on: (PhoneCommand) -> Boolean = allOn) = CommandClaim.of(text.lowercase(), on, now = LocalTime.of(21, 0))

    @Test
    fun theExamplesAreCaughtByTheirOwnCommand() {
        for (c in listOf(PhoneCommand.ALARMS, PhoneCommand.VOLUME, PhoneCommand.FLASHLIGHT)) for (ex in c.examples) {
            assertEquals("\"$ex\"", c, claim(ex)?.command)
        }
    }

    @Test
    fun remindersAndTimersStayWhereTheyWere() {
        val table = listOf(
            "remind me at 6 to call sam" to PhoneCommand.REMINDERS,
            "remind me at 6 am to take out the trash" to PhoneCommand.REMINDERS,
            "set a timer for 8 hours" to PhoneCommand.TIMERS,
            "set a timer for 20 minutes" to PhoneCommand.TIMERS,
            "remind me in 20 minutes to flip the steaks" to PhoneCommand.TIMERS,
            "what reminders do i have" to PhoneCommand.REMINDERS,
            "cancel the timer" to PhoneCommand.TIMERS,
            "stop the alarm" to PhoneCommand.TIMERS,
            "pause" to PhoneCommand.MEDIA,
            "play" to PhoneCommand.MEDIA,
            "skip" to PhoneCommand.MEDIA,
        )
        for ((text, c) in table) assertEquals(text, c, claim(text)?.command)
    }

    @Test
    fun alarmWordsBecomeAlarms() {
        assertTrue(claim("wake me up at 6") is CommandClaim.Alarm)
        assertTrue(claim("set an alarm in 8 hours") is CommandClaim.Alarm)
        assertTrue(claim("cancel my 6 am alarm") is CommandClaim.Alarm)
        assertTrue(claim("what alarms do i have") is CommandClaim.Alarm)
        assertTrue(claim("volume up") is CommandClaim.Volume)
        assertTrue(claim("turn off the flashlight") is CommandClaim.Flashlight)
    }

    @Test
    fun questionsAboutTheTopicGoToTheAssistant() {
        for (t in listOf(
            "what is a good alarm app", "how loud is too loud", "turn up the heat", "turn on the lights", "my alarm did not go off",
            "what is a good flashlight", "play is a word", "the volume of a sphere", "set an alarm", "turn on the light in the kitchen",
        )) assertNull(t, claim(t))
    }

    @Test
    fun aSwitchedOffCommandFallsThroughToTheAssistant() {
        val table = listOf(
            "wake me up at 6" to PhoneCommand.ALARMS,
            "volume up" to PhoneCommand.VOLUME,
            "flashlight on" to PhoneCommand.FLASHLIGHT,
        )
        for ((text, c) in table) {
            assertEquals("$text, on", c, claim(text)?.command)
            assertNull("$text, ${c.id} off", claim(text, CommandClaim.switches(setOf(c), directive = false)))
            // The assistant's own [[do: ...]] still runs it.
            assertEquals("$text, directive", c, claim(text, CommandClaim.switches(setOf(c), directive = true))?.command)
        }
    }

    @Test
    fun theThreeSwitchesLiveInOneFamilyAndAreStored() {
        val f = app.wakelark.settings.PhoneCommandFamily.CONTROLS
        assertEquals(listOf(PhoneCommand.ALARMS, PhoneCommand.VOLUME, PhoneCommand.FLASHLIGHT), f.members)
        assertEquals("alarms,volume,flashlight", PhoneCommand.store(f.withAll(emptySet(), on = false)))
        assertEquals(setOf(PhoneCommand.VOLUME), PhoneCommand.offFrom("volume"))
    }

    @Test
    fun theHelpTextListsThem() {
        val help = PhoneCommand.helpText(emptySet())
        for (word in listOf("Alarms", "Volume", "Flashlight", "Wake me up at 6")) assertTrue(word, help.contains(word))
        assertTrue(PhoneCommand.spokenSummary(emptySet()).contains("the flashlight"))
        assertNotNull(PhoneCommand.byId("alarms"))
    }

    @Test
    fun severalControlsInOneUtteranceRunInOrder() {
        for (said in listOf("set volume to 2 and then set volume to 8", "set volume to 2 set volume to 8", "set volume to 2, set volume to 8".replace(",", ""))) {
            val all = CommandClaim.controlRun(said, allOn)
            assertEquals(said, listOf(20, 80), all?.map { ((it as CommandClaim.Volume).cmd as app.wakelark.volume.VolumeCommand.Set).percent })
        }
        val mixed = CommandClaim.controlRun("flashlight on and turn it up", allOn)
        assertTrue(mixed!![0] is CommandClaim.Flashlight && mixed[1] is CommandClaim.Volume)
    }

    @Test
    fun oneControlOrOtherWordsAreNotARun() {
        assertNull(CommandClaim.controlRun("set volume to 5", allOn))
        assertNull(CommandClaim.controlRun("set volume to 2 and tell me a joke", allOn))
        assertNull(CommandClaim.controlRun("mute and volume up", allOn))
        assertNull(CommandClaim.controlRun("set volume to 2 and then set volume to 8", { it != PhoneCommand.VOLUME }))
    }
}

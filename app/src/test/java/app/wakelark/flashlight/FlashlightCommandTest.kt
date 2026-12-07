package app.wakelark.flashlight

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlashlightCommandTest {
    @Test
    fun parseTable() {
        val table = listOf(
            "flashlight on" to FlashlightCommand.ON,
            "flashlight off" to FlashlightCommand.OFF,
            "turn on the flashlight" to FlashlightCommand.ON,
            "turn the flashlight on" to FlashlightCommand.ON,
            "turn off the flashlight" to FlashlightCommand.OFF,
            "turn the flashlight off" to FlashlightCommand.OFF,
            "Hey Isaac, turn on the torch." to FlashlightCommand.ON,
            "torch on" to FlashlightCommand.ON,
            "switch off the torch" to FlashlightCommand.OFF,
            "flash light on" to FlashlightCommand.ON,
            "light on" to FlashlightCommand.ON,
            "turn on the light" to FlashlightCommand.ON,
            "turn off the light" to FlashlightCommand.OFF,
            "light off" to FlashlightCommand.OFF,
            "turn on the phone light" to FlashlightCommand.ON,
            "toggle the flashlight" to FlashlightCommand.TOGGLE,
            "use the flashlight" to FlashlightCommand.ON,
            "turn on the flashlight please" to FlashlightCommand.ON,
        )
        for ((text, expected) in table) assertEquals(text, expected, FlashlightCommand.parse(text))
    }

    @Test
    fun nearMissesGoToTheAssistant() {
        val no = listOf(
            "turn on the lights", "turn off the lights", "lights on", "lights off", "turn on the light in the kitchen", "turn off the living room light",
            "what is a good flashlight", "flashlight batteries", "my flashlight is broken", "light the fire", "light a candle",
            "is the light on", "the light is on", "light", "flashlight", "torch", "turn on the light bar", "turn on the porch light",
            "turn the music on", "turn it on", "turn on the camera", "turn on the hotspot", "light on the left",
        )
        for (t in no) assertNull(t, FlashlightCommand.parse(t))
    }

    @Test
    fun linesAndWanted() {
        assertEquals("Flashlight on.", FlashlightReply.line(FlashlightReply.Result.ON))
        assertEquals("Flashlight off.", FlashlightReply.line(FlashlightReply.Result.OFF))
        assertEquals("The camera is busy, close the camera first.", FlashlightReply.line(FlashlightReply.Result.BUSY))
        assertTrue(FlashlightReply.wanted(FlashlightCommand.ON, null))
        assertFalse(FlashlightReply.wanted(FlashlightCommand.OFF, true))
        assertFalse(FlashlightReply.wanted(FlashlightCommand.TOGGLE, true))
        assertTrue(FlashlightReply.wanted(FlashlightCommand.TOGGLE, false))
        assertTrue(FlashlightReply.wanted(FlashlightCommand.TOGGLE, null))
        assertTrue(FlashlightReply.toneOk(FlashlightReply.Result.ON))
        assertFalse(FlashlightReply.toneOk(FlashlightReply.Result.BUSY))
    }

    @Test
    fun aFirstToggleWaitsForTheTorchState() {
        assertTrue(FlashlightReply.needsProbe(FlashlightCommand.TOGGLE, null, watching = false))
        assertFalse(FlashlightReply.needsProbe(FlashlightCommand.TOGGLE, null, watching = true))
        assertFalse(FlashlightReply.needsProbe(FlashlightCommand.TOGGLE, true, watching = false))
        assertFalse(FlashlightReply.needsProbe(FlashlightCommand.ON, null, watching = false))
        assertFalse(FlashlightReply.needsProbe(FlashlightCommand.OFF, null, watching = false))
    }
}

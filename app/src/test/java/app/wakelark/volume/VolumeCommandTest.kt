package app.wakelark.volume

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VolumeCommandTest {
    @Test
    fun parseTable() {
        val table = listOf(
            "volume up" to VolumeCommand.Up(1),
            "turn the volume up" to VolumeCommand.Up(1),
            "turn up the volume" to VolumeCommand.Up(1),
            "turn it up" to VolumeCommand.Up(1),
            "louder" to VolumeCommand.Up(1),
            "a bit louder" to VolumeCommand.Up(1),
            "make it louder" to VolumeCommand.Up(1),
            "raise the volume" to VolumeCommand.Up(1),
            "increase the volume" to VolumeCommand.Up(1),
            "turn the volume up a lot" to VolumeCommand.Up(3),
            "a lot louder" to VolumeCommand.Up(3),
            "much louder" to VolumeCommand.Up(3),
            "Hey Isaac, volume down." to VolumeCommand.Down(1),
            "turn it down" to VolumeCommand.Down(1),
            "turn down the volume" to VolumeCommand.Down(1),
            "lower the volume" to VolumeCommand.Down(1),
            "quieter" to VolumeCommand.Down(1),
            "make it a bit quieter" to VolumeCommand.Down(1),
            "turn the music down a lot" to VolumeCommand.Down(3),
            "set volume to 5" to VolumeCommand.Set(50),
            "set the volume to five" to VolumeCommand.Set(50),
            "volume 7" to VolumeCommand.Set(70),
            "volume 0" to VolumeCommand.Set(0),
            "volume to 10" to VolumeCommand.Set(100),
            "set volume to 50 percent" to VolumeCommand.Set(50),
            "volume 30%" to VolumeCommand.Set(30),
            "max volume" to VolumeCommand.Set(100),
            "volume max" to VolumeCommand.Set(100),
            "turn it all the way up" to VolumeCommand.Set(100),
            "mute" to VolumeCommand.Mute,
            "mute the volume" to VolumeCommand.Mute,
            "unmute" to VolumeCommand.Unmute,
            "make the volume lower" to VolumeCommand.Down(1),
            "make the music higher" to VolumeCommand.Up(1),
            "volume lower" to VolumeCommand.Down(1),
            "volume higher" to VolumeCommand.Up(1),
            "get it quieter" to VolumeCommand.Down(1),
            "what's the volume" to VolumeCommand.Query,
            "what is the volume level" to VolumeCommand.Query,
        )
        for ((text, expected) in table) assertEquals(text, expected, VolumeCommand.parse(text))
    }

    @Test
    fun nearMissesGoToTheAssistant() {
        val no = listOf(
            "how loud is too loud", "turn up the heat", "turn down the thermostat", "the volume of a sphere", "what is a good volume for a podcast",
            "volume 50", "set the volume to 11", "up", "down", "turn up", "make it up to me", "mute the microphone", "mute yourself",
            "play something louder", "my volume is too low", "is it louder in the car", "how do i raise the volume on my tv",
            "turn the lights down", "put it down", "bring it up with him", "louder than what", "volume of the bass guitar",
            "make it lower", "make it higher", "get it lower", "get it higher", "make that lower", "make this higher",
            "raise the roof", "lower the blinds", "drop the volume knob", "what is the volume of a liter",
        )
        for (t in no) assertNull(t, VolumeCommand.parse(t))
    }

    @Test
    fun stepsAreAboutTenPercentOfTheRange() {
        assertEquals(2, VolumePlan.stepSize(15))   // media on most phones: 1.5 rounds to 2
        assertEquals(1, VolumePlan.stepSize(7))    // call stream
        assertEquals(10, VolumePlan.stepSize(100))
        assertEquals(1, VolumePlan.stepSize(3))
    }

    @Test
    fun levelsClampAndNeverOvershoot() {
        // media range 0..15
        assertEquals(9, VolumePlan.target(VolumeCommand.Up(1), 7, 15))
        assertEquals(15, VolumePlan.target(VolumeCommand.Up(3), 13, 15))
        assertEquals(0, VolumePlan.target(VolumeCommand.Down(3), 4, 15))
        assertEquals(7, VolumePlan.target(VolumeCommand.Set(50), 3, 15))
        assertEquals(3, VolumePlan.target(VolumeCommand.Set(50), 3, 7))   // never above the ask
        assertEquals(7, VolumePlan.target(VolumeCommand.Set(100), 3, 7))
        assertEquals(15, VolumePlan.target(VolumeCommand.Set(100), 3, 15))
        assertEquals(0, VolumePlan.target(VolumeCommand.Set(0), 3, 15))
        assertNull(VolumePlan.target(VolumeCommand.Mute, 3, 15))
        // "a lot" is three steps and only that many
        assertEquals(7 + 6, VolumePlan.target(VolumeCommand.Up(3), 7, 15))
    }

    @Test
    fun theSpokenScaleIsZeroToTen() {
        assertEquals(5, VolumePlan.scale10(8, 15))
        assertEquals(10, VolumePlan.scale10(15, 15))
        assertEquals(0, VolumePlan.scale10(0, 15))
        assertEquals(0, VolumePlan.scale10(3, 0))
        assertEquals(6, VolumePlan.scale10(4, 7))
    }

    @Test
    fun lines() {
        assertEquals("Volume 6.", VolumePlan.line(VolumeCommand.Up(1), 7, 9, 15))
        assertEquals("Volume is at maximum.", VolumePlan.line(VolumeCommand.Up(1), 15, 15, 15))
        // 2026-11-13 18:26:57, Uconnect over Bluetooth: the phone is as loud as it goes, the knob is the car's.
        assertEquals("The phone is at full volume. Use the car's volume knob.", VolumePlan.line(VolumeCommand.Up(1), 15, 15, 15, bluetooth = true))
        assertEquals("Volume 9. If it sounds the same, use the car's volume knob.", VolumePlan.line(VolumeCommand.Up(1), 12, 14, 15, bluetooth = true))
        assertEquals("Volume 6 on the phone. If it sounds the same, use the car's volume knob.", VolumePlan.line(VolumeCommand.Query, 9, 9, 15, bluetooth = true))
        assertEquals("Volume 6.", VolumePlan.line(VolumeCommand.Query, 9, 9, 15))
        assertEquals("Volume is already at zero.", VolumePlan.line(VolumeCommand.Down(1), 0, 0, 15))
        assertEquals("Volume 5.", VolumePlan.line(VolumeCommand.Query, 8, 8, 15))
        assertEquals("Muted.", VolumePlan.line(VolumeCommand.Query, 8, 8, 15, muted = true))
        // Holding the earbuds, mute touches only the media stream: the query says so.
        assertEquals("Media is muted.", VolumePlan.line(VolumeCommand.Query, 8, 8, 15, muted = true, bluetooth = true))
        assertEquals("Muted. Say unmute to bring sound back.", VolumePlan.line(VolumeCommand.Mute, 8, 8, 15))
        assertEquals("Unmuted. Volume 5.", VolumePlan.line(VolumeCommand.Unmute, 8, 8, 15))
    }

    @Test
    fun streamChoice() {
        assertEquals(listOf(VolumeStreams.MEDIA), VolumeStreams.of(inRealCall = false, appHoldsHeadset = false))
        assertEquals(listOf(VolumeStreams.CALL), VolumeStreams.of(inRealCall = true, appHoldsHeadset = false))
        // Talking to the assistant over the earbuds: music and the reply stream move together.
        // The reported stream (first) is the one the voice plays on: the call stream while the link is held (ConversationAudio.playbackStream).
        assertEquals(listOf(VolumeStreams.CALL, VolumeStreams.MEDIA), VolumeStreams.of(inRealCall = false, appHoldsHeadset = true))
        assertEquals(5, VolumeStreams.levelFor(5, 10))
        assertEquals(3, VolumeStreams.levelFor(5, 7))
        assertEquals(7, VolumeStreams.levelFor(10, 7))
    }

    @Test
    fun silenceIsReportedBeforeItIsApplied() {
        assertEquals(true, VolumePlan.silences(VolumeCommand.Mute, null))
        assertEquals(true, VolumePlan.silences(VolumeCommand.Set(0), 0))
        assertEquals(true, VolumePlan.silences(VolumeCommand.Down(3), 0))
        assertEquals(false, VolumePlan.silences(VolumeCommand.Down(1), 6))
        assertEquals(false, VolumePlan.silences(VolumeCommand.Unmute, null))
        assertEquals(false, VolumePlan.silences(VolumeCommand.Query, null))
    }

    @Test
    fun aMutedMediaStreamIsReportedWhileTheAppHoldsTheEarbuds() {
        val held = VolumeStreams.of(inRealCall = false, appHoldsHeadset = true)
        assertEquals(true, VolumeStreams.anyMuted(held) { it == VolumeStreams.MEDIA })
        assertEquals(false, VolumeStreams.anyMuted(held) { it == VolumeStreams.CALL })
        assertEquals(false, VolumeStreams.anyMuted(held) { false })
    }

    @Test
    fun theCallStreamIsNeverMutedOrZeroed() {
        assertEquals(listOf(VolumeStreams.MEDIA), VolumeStreams.mutable(listOf(VolumeStreams.MEDIA, VolumeStreams.CALL)))
        assertEquals(emptyList<Int>(), VolumeStreams.mutable(listOf(VolumeStreams.CALL)))
        assertEquals(1, VolumeStreams.floor(VolumeStreams.CALL))
        assertEquals(0, VolumeStreams.floor(VolumeStreams.MEDIA))
        // Down to the bottom on the call stream stops at 1 notch; on media it reaches 0.
        assertEquals(1, VolumePlan.target(VolumeCommand.Down(3), 2, 7, VolumeStreams.floor(VolumeStreams.CALL)))
        assertEquals(1, VolumePlan.target(VolumeCommand.Set(0), 4, 7, VolumeStreams.floor(VolumeStreams.CALL)))
        assertEquals(0, VolumePlan.target(VolumeCommand.Set(0), 4, 15, VolumeStreams.floor(VolumeStreams.MEDIA)))
    }
}

package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CameraModeCommandTest {
    private fun on(s: String) = CameraModeCommand.parse(s, active = true)
    private fun off(s: String) = CameraModeCommand.parse(s, active = false)

    @Test
    fun entering() {
        for (s in listOf("camera mode", "Camera mode.", "open camera mode", "switch to camera mode", "hey Isaac, camera mode please",
                "can you look with me", "let's look with me", "live camera", "turn on the camera mode",
                "start the camera view")) {
            assertEquals(s, CameraModeCommand.ENTER, off(s))
            assertEquals(s, CameraModeCommand.ENTER, on(s))
        }
    }

    /** [[do: camera mode]] from the assistant runs through the same parser. */
    @Test
    fun theDirectivePhraseEnters() = assertEquals(CameraModeCommand.ENTER, off("camera mode"))

    @Test
    fun sentencesThatMentionTheCameraDoNotEnter() {
        for (s in listOf("what is camera mode", "camera mode was slow yesterday", "how do I use camera mode",
                "the camera mode on my phone is broken", "look with me at the budget tomorrow", "can you look at the weather",
                "I want to watch me work videos", "open the camera", "")) {
            assertNull(s, off(s))
        }
    }

    @Test
    fun leavingOnlyWhileOn() {
        for (s in listOf("stop camera", "stop the camera", "close the camera", "exit camera mode", "camera off", "Camera mode off, thanks.",
                "turn off the camera", "done with the camera", "no more camera")) {
            assertEquals(s, CameraModeCommand.LEAVE, on(s))
            assertNull(s, off(s))
        }
        assertNull(on("stop the camera from overheating next time"))
        assertNull(on("stop"))
    }

    @Test
    fun backToLive() {
        for (s in listOf("back", "go live", "back to live", "unfreeze")) assertEquals(s, CameraModeCommand.LIVE, on(s))
        assertNull(off("back"))
        assertNull(on("go back to the first one"))
    }

    /**
     * Camera mode is checked before the media commands, so these must stay null or they stop
     * rewinding the player in camera mode (review 2026-10-29: "go back" answered "Live.").
     */
    @Test
    fun mediaWordsAreNotCameraWords() {
        for (s in listOf("go back", "Go back.", "go back a bit", "go back thirty seconds", "rewind", "skip", "next track", "pause", "play")) {
            assertNull(s, on(s))
            assertNull(s, off(s))
            assertEquals(s, true, app.wakelark.media.MediaCommand.parse(s) != null)
        }
    }

    @Test
    fun lookWords() {
        for (s in listOf("look", "Look.", "what about now", "how about now?", "this one", "and this one", "what about this one",
                "how about that one", "look again", "and now", "can you see it now", "what do you see", "take a look", "okay look")) {
            assertEquals(s, CameraModeCommand.LOOK, on(s))
            assertNull(s, off(s))
        }
    }

    /** In camera mode these still go to the look call, with the whole sentence, not as a bare look. */
    @Test
    fun questionsAreNotBareLooks() {
        for (s in listOf("which of these is best for the lawn", "is this one safe for dogs", "look at the price on the left one",
                "this one is cheaper right", "now tell me which is bigger",
                // Bare "now" is often a thinking pause before the question, so it waits like any sentence.
                "now")) {
            assertNull(s, on(s))
        }
    }

    @Test
    fun watchPhrasesStartWatchModeFromAnywhere() {
        for (s in listOf("watch me work", "Watch me work.", "hey Isaac, watch me work please", "watch me work on the drone frame",
                "start watch mode", "watch mode", "turn on watch mode", "keep watching", "watch what I'm doing")) {
            assertEquals(s, CameraModeCommand.WATCH, off(s))
            assertEquals(s, CameraModeCommand.WATCH, on(s))
        }
        for (s in listOf("watch quietly", "watch me work quietly", "quiet watch mode", "start quiet watch", "watch me quietly")) {
            assertEquals(s, CameraModeCommand.WATCH_QUIET, off(s))
        }
    }

    @Test
    fun stopWatchingOnlyMeansSomethingWhileCameraModeIsOn() {
        for (s in listOf("stop watching", "stop watching me", "stop watch mode", "watch mode off", "turn off the watch mode", "no more watching")) {
            assertEquals(s, CameraModeCommand.UNWATCH, on(s))
            assertNull(s, off(s))
        }
        // The camera itself stays on: this is not a LEAVE.
        assertEquals(CameraModeCommand.LEAVE, on("stop camera"))
    }

    @Test
    fun sentencesThatOnlyMentionWatchingStayOrdinary() {
        for (s in listOf("watch me work videos are boring", "I want to watch a movie", "can you watch the baby monitor", "my watch mode is broken",
                "watch out", "stop watching tv", "what is watch mode")) {
            assertNull(s, on(s)); assertNull(s, off(s))
        }
    }
}

class ZoomCommandParseTest {
    private fun on(s: String) = CameraModeCommand.parse(s, active = true)
    private fun off(s: String) = CameraModeCommand.parse(s, active = false)

    @Test
    fun zoomWordsOnlyWhileCameraModeIsOn() {
        val table = mapOf(
            "zoom in" to CameraModeCommand.ZOOM_IN, "Zoom in." to CameraModeCommand.ZOOM_IN, "zoom in a bit" to CameraModeCommand.ZOOM_IN,
            "hey Isaac zoom in please" to CameraModeCommand.ZOOM_IN, "zoom closer" to CameraModeCommand.ZOOM_IN,
            "zoom in more" to CameraModeCommand.ZOOM_IN_MORE, "zoom in again" to CameraModeCommand.ZOOM_IN_MORE, "more zoom" to CameraModeCommand.ZOOM_IN_MORE,
            "zoom all the way in" to CameraModeCommand.ZOOM_MAX, "zoom in all the way" to CameraModeCommand.ZOOM_MAX, "max zoom" to CameraModeCommand.ZOOM_MAX,
            "zoom out" to CameraModeCommand.ZOOM_RESET, "reset zoom" to CameraModeCommand.ZOOM_RESET, "no zoom" to CameraModeCommand.ZOOM_RESET,
            "zoom all the way out" to CameraModeCommand.ZOOM_RESET, "normal zoom" to CameraModeCommand.ZOOM_RESET,
        )
        for ((s, cmd) in table) {
            assertEquals(s, cmd, on(s))
            assertNull(s, off(s))
        }
    }

    @Test
    fun sentencesThatMentionZoomStayWithTheAssistant() {
        for (s in listOf("how do I zoom in on a map", "the zoom call is at three", "zoom in on the left one and read it",
                "can you zoom the meeting link", "zoom", "I forgot my zoom password")) {
            assertNull(s, on(s))
        }
    }
}

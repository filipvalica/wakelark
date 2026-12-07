package app.wakelark.wakeword

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeCalibrateCommandTest {
    @Test fun spokenFormsAreCaught() {
        listOf(
            "Calibrate the wake word",
            "calibrate wake word",
            "Calibrate the wake word.",
            "calibrate the wake phrase for this setup",
            "please calibrate my wake word",
            "can you calibrate the wake word",
            "recalibrate the wake word",
            "start wake calibration",
            "run the wake word calibration",
            "wake word calibration",
            "calibrate wake for this car",
            "calibrate the wake word now",
            "let's calibrate the wake word",
        ).forEach { assertTrue(it, WakeCalibrateCommand.matches(it)) }
    }

    @Test fun otherSentencesAreNot() {
        listOf(
            "",
            "calibrate the oven",
            "calibrate my watch",
            "calibrate the compass",
            "what is the wake word",
            "change the wake word",
            "set a wake up alarm",
            "my wake word calibration keeps failing because the car is loud and nothing works",
            "turn on wake word",
            "hey isaac",
        ).forEach { assertFalse(it, WakeCalibrateCommand.matches(it)) }
    }
}

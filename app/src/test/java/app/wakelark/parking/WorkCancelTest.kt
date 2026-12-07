package app.wakelark.parking

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkCancelTest {

    @Test
    fun cancelWordsEndTheWait() {
        listOf(
            "cancel", "Cancel.", "cancel that", "never mind", "nevermind", "forget it", "stop", "stop it please",
            "hey isaac cancel", "I'm done", "stop listening", "abort",
        ).forEach { assertTrue(it, WorkCancel.isCancel(it)) }
    }

    @Test
    fun sentencesAndNoiseDoNot() {
        listOf(
            "", "   ", "cancel my subscription to the gym", "stop at the next light", "where did I park",
            "yeah", "okay", "thanks", "play some music",
        ).forEach { assertFalse(it, WorkCancel.isCancel(it)) }
    }
}

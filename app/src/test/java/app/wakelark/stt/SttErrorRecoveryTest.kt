package app.wakelark.stt

import app.wakelark.service.sliceAfter
import app.wakelark.service.sliceBefore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SttErrorRecoveryTest {
    @Test fun diedMidListenDeliversABlank() = assertTrue(SttErrorRecovery.deliverBlank(sessionWasOpen = true, readySinceStart = true))
    @Test fun failedBeforeReadyHasItsOwnCallback() = assertFalse(SttErrorRecovery.deliverBlank(true, false))
    @Test fun aStopWeAskedForDeliversNothing() = assertFalse(SttErrorRecovery.deliverBlank(false, true))
    @Test fun neitherDeliversNothing() = assertFalse(SttErrorRecovery.deliverBlank(false, false))

    /** The 15 s custom-VAD activation was never stored, so a stopped session left it pending to fire in the next one. */
    @Test fun theVadActivationDiesWithItsSession() {
        val src = File("src/main/java/app/wakelark/stt/AndroidSttEngine.kt").readText()
        val clear = src.sliceAfter("private fun clearCustomVad() {").sliceBefore("\n    }")
        assertTrue(clear.contains("customVadActivateRunnable?.let { mainHandler.removeCallbacks(it) }"))
        assertTrue(src.contains("customVadActivateRunnable = activateVad"))
        assertTrue(src.contains("sttListenEpoch != listenEpoch"))
    }
}

class VadCutoffTest {
    /** The VAD cutoff used stopListening(), which cleared the watchdogs and waited for a final Google rarely sends. */
    @Test fun vadCutoffDeliversTheLastPartial() {
        val src = File("src/main/java/app/wakelark/stt/AndroidSttEngine.kt").readText()
        val vad = src.sliceAfter("endpoint(\"vad\")").sliceBefore("return@Runnable")
        assertTrue(vad.contains("finishWithLastPartial()"))
        assertFalse(vad.contains("stopListening()"))
    }
}

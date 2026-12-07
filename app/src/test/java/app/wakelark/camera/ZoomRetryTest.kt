package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomRetryTest {
    @Test
    fun blurredShotsAreRetakenUpToThree() {
        assertEquals(true, ZoomRetry.retake(blurred = true, shots = 1))
        assertEquals(true, ZoomRetry.retake(blurred = true, shots = 2))
        assertEquals(false, ZoomRetry.retake(blurred = true, shots = 3))
        assertEquals(false, ZoomRetry.retake(blurred = false, shots = 1))
    }

    @Test
    fun noRetakeStartsLateAndTheCapFitsAllRetries() {
        assertEquals(true, ZoomRetry.retake(true, 1, ZoomRetry.RETAKE_UNTIL_MS - 1))
        assertEquals(false, ZoomRetry.retake(true, 1, ZoomRetry.RETAKE_UNTIL_MS))
        assertEquals(true, ZoomRetry.ONE_SHOT_CAP_MS > ZoomRetry.RETAKE_UNTIL_MS + 18_000L)
    }

    @Test
    fun holdStillReadsAsBlurred() {
        val a = LookAnswer.parse("""{"say":"Too blurry to read.","boxes":[],"request":"hold_still","speak":true}""", 1024, 768, zoomed = true)
        assertEquals(true, a?.blurred)
    }
}

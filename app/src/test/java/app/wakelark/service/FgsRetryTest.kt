package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FgsRetryTest {
    @Test
    fun noPermissionMeansNoTimer() {
        // 2026-10-29 17:22:20: RECORD_AUDIO not granted yet, setup open, a refusal every 1.5 s.
        assertNull(FgsRetry.nextDelayMs(0, micGranted = false))
        assertNull(FgsRetry.nextDelayMs(3, micGranted = false))
    }

    @Test
    fun aScreenStateRefusalRetriesAFewTimesThenStops() {
        assertEquals(FgsRetry.DELAY_MS, FgsRetry.nextDelayMs(0, micGranted = true))
        assertEquals(FgsRetry.DELAY_MS, FgsRetry.nextDelayMs(FgsRetry.MAX_RETRIES - 1, micGranted = true))
        assertNull(FgsRetry.nextDelayMs(FgsRetry.MAX_RETRIES, micGranted = true))
    }
}

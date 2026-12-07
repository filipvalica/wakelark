package app.wakelark.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class CueTimingActionTest {
    @Test
    fun aPlayerWaitsForTheHeadsetToBeReleased() {
        // A tone end cue of about 505 ms: released at 705 ms, plus the margin.
        assertEquals(1005L, CueTiming.actionDelayMs(800L, CueTiming.releaseAfterMs(505L)))
        // A spoken end cue of 1.8 s: 2000 + 300.
        assertEquals(2300L, CueTiming.actionDelayMs(800L, CueTiming.releaseAfterMs(1800L)))
        // No cue played: the wanted delay stands.
        assertEquals(800L, CueTiming.actionDelayMs(800L, CueTiming.releaseAfterMs(0L)))
        assertEquals(300L, CueTiming.actionDelayMs(300L, 0L))
    }
}

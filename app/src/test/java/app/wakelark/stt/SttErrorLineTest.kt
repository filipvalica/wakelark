package app.wakelark.stt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SttErrorLineTest {
    @Test
    fun networkAndServerFailuresAreSaid() {
        // 2026-10-29 16:37:32: code 2, "Network error", after twenty silent seconds.
        for (code in listOf(1, 2, 4)) assertEquals("code $code", SttErrorLine.LINE, SttErrorLine.forCode(code))
    }

    @Test
    fun everythingElseStaysQuiet() {
        // 0 = no error, 3 audio, 5 client, 6 speech timeout, 7 no match, 8 busy, 9 permissions, 11 disconnected.
        for (code in listOf(0, 3, 5, 6, 7, 8, 9, 11, 12)) assertNull("code $code", SttErrorLine.forCode(code))
    }
}

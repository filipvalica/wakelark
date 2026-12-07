package app.wakelark.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class WriteModeTest {
    @Test
    fun headerIsTheAgreedContract() {
        assertEquals("x-write-mode", WriteMode.HEADER)
        val cases = listOf(
            Triple("confirm", 5, "confirm"),
            Triple("undo", 5, "undo:5"),
            Triple("undo", 8, "undo:8"),
            Triple("undo", 1, "undo:3"),
            Triple("undo", 60, "undo:10"),
            Triple(null, 5, "confirm"),
            Triple("write", 5, "confirm"),
            Triple("", 5, "confirm"),
        )
        for ((mode, secs, want) in cases) assertEquals("$mode $secs", want, WriteMode.header(mode, secs))
    }

    @Test
    fun unknownStoredValueIsTheSafeMode() {
        assertEquals("confirm", WriteMode.clean(null))
        assertEquals("confirm", WriteMode.clean("anything"))
        assertEquals("undo", WriteMode.clean("undo"))
    }

    @Test
    fun windowFollowsTheCancelSliderRange() {
        assertEquals(3, WriteMode.MIN_SECONDS)
        assertEquals(10, WriteMode.MAX_SECONDS)
    }
}

package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryFrameTest {
    @Test
    fun theHeldFrameGoesToTheRetryOnce() {
        val r = RetryFrame<String>()
        r.hold("shelf", 1_000)
        assertTrue(r.holding)
        assertEquals("shelf", r.take(9_000))
        assertNull(r.take(9_100))
        assertFalse(r.holding)
    }

    @Test
    fun aFrameTooOldIsDroppedAndNothingHeldIsNull() {
        val r = RetryFrame<String>()
        assertNull(r.take(0))
        r.hold("old", 1_000)
        assertNull(r.take(1_000 + RetryFrame.MAX_AGE_MS + 1))
        assertFalse(r.holding)
    }

    @Test
    fun aNewHoldReplacesTheOldAndANullHoldKeepsIt() {
        val r = RetryFrame<String>()
        r.hold("a", 0)
        r.hold(null, 100)
        r.hold("b", 200)
        assertEquals("b", r.take(300))
    }

    @Test
    fun clearDropsIt() {
        val r = RetryFrame<String>()
        r.hold("a", 0)
        r.clear()
        assertNull(r.take(10))
    }
}

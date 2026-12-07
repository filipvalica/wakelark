package app.wakelark.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResponseIdKeeperTest {
    @Test fun aCutStreamHandsOverItsIdOnce() {
        val k = ResponseIdKeeper()
        k.created("resp_1")
        assertEquals("resp_1", k.takeOnCancel())
        assertNull(k.takeOnCancel())
    }

    @Test fun aFinishedStreamHasNothingToHandOver() {
        val k = ResponseIdKeeper()
        k.created("resp_1")
        k.completed()
        assertNull(k.takeOnCancel())
    }

    @Test fun aStreamWithNoIdHandsOverNothing() {
        val k = ResponseIdKeeper()
        k.created(null)
        k.created("  ")
        assertNull(k.takeOnCancel())
    }

    @Test fun resetForgetsThePreviousStream() {
        val k = ResponseIdKeeper()
        k.created("resp_1")
        k.reset()
        assertNull(k.takeOnCancel())
    }

    @Test fun theIdIsTrimmed() {
        val k = ResponseIdKeeper()
        k.created(" resp_2 ")
        assertEquals("resp_2", k.takeOnCancel())
    }
}

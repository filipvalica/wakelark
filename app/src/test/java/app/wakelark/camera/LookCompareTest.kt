package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LookCompareTest {
    @Test fun comparisonsAreRecognised() {
        listOf(
            "this one or the one before", "is this one cheaper than the last one", "compare this with the previous one",
            "which is better this or the last", "compare it to the one before", "the previous one or this one",
            "that one versus the earlier one", "is this better than the other one", "go back to the one before",
        ).forEach { assertTrue(it, LookCompare.asks(it)) }
    }

    @Test fun ordinaryQuestionsAreNot() {
        listOf(
            "which one is best", "look along the shelf", "what is this", "read the label", "now the second shelf",
            "is this the last one in stock", "take a look at this", "how much is this one",
        ).forEach { assertFalse(it, LookCompare.asks(it)) }
    }

    @Test fun theEarlierFrameNeedsTheWordsAndTheSameShape() {
        assertEquals("prev", LookCompare.earlier("this one or the one before", "prev") { true })
        assertNull(LookCompare.earlier("which one is best", "prev") { true })
        assertNull(LookCompare.earlier("this one or the one before", "prev") { false })
        assertNull(LookCompare.earlier<String>("this one or the one before", null) { true })
    }
}

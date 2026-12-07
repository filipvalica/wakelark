package app.wakelark.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ThumbBudgetTest {
    @Test fun budgetIsAThirtySecondthOfTheHeapBetweenTwoAndEightMegabytes() {
        assertEquals(2 * 1024, ThumbBudget.cacheKb(32L * 1024 * 1024))     // small heap: floor
        assertEquals(4 * 1024, ThumbBudget.cacheKb(128L * 1024 * 1024))
        assertEquals(8 * 1024, ThumbBudget.cacheKb(256L * 1024 * 1024))
        assertEquals(8 * 1024, ThumbBudget.cacheKb(512L * 1024 * 1024))    // big heap: ceiling
    }

    @Test fun everyBitmapCostsAtLeastOne() {
        assertEquals(1, ThumbBudget.sizeKb(0))
        assertEquals(1, ThumbBudget.sizeKb(1023))
        assertEquals(1024, ThumbBudget.sizeKb(1024 * 1024))
        assertEquals(480, ThumbBudget.sizeKb(480 * 1024))
    }
}

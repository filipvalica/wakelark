package app.wakelark.parking

import app.wakelark.parking.FixPlan.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FixPlanTest {
    private val all = setOf("gps", "network", "fused", "passive")

    @Test
    fun fusedFirstOnAndroid12ThenTheNetwork() {
        assertEquals(listOf(Step("fused", 20_000L), Step("network", 5_000L)), FixPlan.steps(all, 31, 20_000L))
        assertEquals(listOf(Step("fused", 20_000L), Step("network", 5_000L)), FixPlan.steps(all, 35, 20_000L))
    }

    @Test
    fun olderPhonesStartWithGpsEvenIfFusedIsListed() {
        assertEquals(listOf(Step("gps", 10_000L), Step("network", 5_000L)), FixPlan.steps(all, 30, 10_000L))
        assertEquals(listOf(Step("gps", 10_000L)), FixPlan.steps(setOf("gps", "passive"), 30, 10_000L))
    }

    @Test
    fun networkAloneIsNotTriedTwice() {
        assertEquals(listOf(Step("network", 20_000L)), FixPlan.steps(setOf("network", "passive"), 34, 20_000L))
    }

    @Test
    fun nothingEnabledMeansNoSteps() {
        assertTrue(FixPlan.steps(emptySet(), 34, 20_000L).isEmpty())
        assertTrue(FixPlan.steps(setOf("passive"), 34, 20_000L).isEmpty())
    }

    @Test
    fun lastKnownIsUsableForAFewMinutes() {
        assertTrue(FixPlan.lastKnownUsable(0))
        assertTrue(FixPlan.lastKnownUsable(179_000))
        assertFalse(FixPlan.lastKnownUsable(181_000))
        assertFalse(FixPlan.lastKnownUsable(-1))
    }

    @Test
    fun noAccuracyFromTheProviderStaysNull() {
        assertNull(FixPlan.accuracyOrNull(false, 0f))
        assertNull(FixPlan.accuracyOrNull(true, 0f))
        assertEquals(12f, FixPlan.accuracyOrNull(true, 12f))
    }
}

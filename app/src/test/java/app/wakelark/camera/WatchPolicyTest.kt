package app.wakelark.camera

import app.wakelark.camera.WatchPolicy.Thermal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchPolicyTest {
    @Test
    fun thermalLevelsFollowTheSpecThresholds() {
        val n = Thermal.NORMAL
        assertEquals(Thermal.NORMAL, WatchPolicy.thermal(0.5f, 0, n))
        assertEquals(Thermal.NORMAL, WatchPolicy.thermal(0.85f, 0, n))
        assertEquals(Thermal.HOT, WatchPolicy.thermal(0.86f, 0, n))
        assertEquals(Thermal.HOT, WatchPolicy.thermal(0.95f, 0, n))
        assertEquals(Thermal.PAUSED, WatchPolicy.thermal(0.96f, 0, n))
        assertEquals(Thermal.PAUSED, WatchPolicy.thermal(1.2f, 0, Thermal.HOT))
    }

    @Test
    fun aLevelIsLeftOnlyBelowItsLineWithAMargin() {
        assertEquals(Thermal.HOT, WatchPolicy.thermal(0.82f, 0, Thermal.HOT))
        assertEquals(Thermal.NORMAL, WatchPolicy.thermal(0.79f, 0, Thermal.HOT))
        assertEquals(Thermal.PAUSED, WatchPolicy.thermal(0.92f, 0, Thermal.PAUSED))
        assertEquals(Thermal.HOT, WatchPolicy.thermal(0.89f, 0, Thermal.PAUSED))
    }

    @Test
    fun withoutAHeadroomReadingTheStatusDecides() {
        assertEquals(Thermal.NORMAL, WatchPolicy.thermal(Float.NaN, 1, Thermal.NORMAL))
        assertEquals(Thermal.HOT, WatchPolicy.thermal(Float.NaN, 2, Thermal.NORMAL))
        assertEquals(Thermal.PAUSED, WatchPolicy.thermal(Float.NaN, 3, Thermal.NORMAL))
        assertEquals(Thermal.PAUSED, WatchPolicy.thermal(Float.NaN, 5, Thermal.NORMAL))
    }

    @Test
    fun heatSlowsTheStreamAndLengthensTheCap() {
        assertEquals(300L, WatchPolicy.analysisIntervalMs(Thermal.NORMAL))
        assertEquals(1_000L, WatchPolicy.analysisIntervalMs(Thermal.HOT))
        assertEquals(3_000L, WatchPolicy.analysisIntervalMs(Thermal.PAUSED))
        assertEquals(12_000L, WatchPolicy.gateIntervalMs(12, Thermal.NORMAL))
        assertEquals(30_000L, WatchPolicy.gateIntervalMs(12, Thermal.HOT))
        assertEquals(45_000L, WatchPolicy.gateIntervalMs(45, Thermal.HOT))     // already longer than the hot cap
        assertNull(WatchPolicy.gateIntervalMs(12, Thermal.PAUSED))
    }

    @Test
    fun theIntervalSettingStaysInTenToSixty() {
        assertEquals(10, WatchPolicy.clampIntervalS(2))
        assertEquals(60, WatchPolicy.clampIntervalS(600))
        assertEquals(12, WatchPolicy.clampIntervalS(12))
        assertEquals(10_000L, WatchPolicy.gateIntervalMs(1, Thermal.NORMAL))
    }

    @Test
    fun cameraModeClosesIdleAfterFiveMinutesUnlessWatching() {
        assertFalse(WatchPolicy.shouldCloseIdle(299_000, false))
        assertTrue(WatchPolicy.shouldCloseIdle(301_000, false))
        assertFalse(WatchPolicy.shouldCloseIdle(3_600_000, true))
    }

    @Test
    fun oneRemarkPerTwoMinutesUnlessTheSceneChangedALot() {
        val l = RemarkLimiter()
        assertTrue(l.allow(1_000, 8.0))
        l.spoke(1_000)
        assertFalse(l.allow(60_000, 8.0))
        assertTrue(l.allow(60_000, 45.0))          // the whole view changed
        assertFalse(l.allow(120_999, 8.0))
        assertTrue(l.allow(121_000, 8.0))
        l.reset()
        assertTrue(l.allow(121_500, 8.0))
    }

    @Test
    fun statsCountEverythingAndWorkOutTheBatteryDrop() {
        val st = WatchStats(startMs = 0, batteryAtStart = 80)
        st.sentFrame(); st.sentFrame(); st.sentFrame()
        st.cost(0.0008); st.cost(0.0008); st.cost(0.0011)
        st.spokeRemark(); st.silentFrame(); st.suppressedRemark(); st.droppedBusy()
        assertEquals(listOf(3, 1, 1, 1, 1), listOf(st.gated, st.spoken, st.silent, st.suppressed, st.dropped))
        assertEquals(0.0027, st.costUsd, 1e-9)
        assertNull(st.batteryPer10Min(30_000, 79))                       // under a minute
        assertEquals(2.0, st.batteryPer10Min(600_000, 78)!!, 1e-9)      // 2 % in 10 minutes
        assertNull(WatchStats(0, -1).batteryPer10Min(600_000, 70))
        val line = st.line(600_000, 78)
        assertTrue(line, line.startsWith("watch: 10min gated=3 spoken=1 silent=1 suppressed=1 dropped=1 cost=\$0.0027 battery=78%"))
    }

    @Test
    fun aLookWaitsOneAnalysisIntervalForAFreshFrame() {
        assertEquals(450L, WatchPolicy.settleWaitMs(Thermal.NORMAL))
        assertEquals(1_150L, WatchPolicy.settleWaitMs(Thermal.HOT))
        assertEquals(3_150L, WatchPolicy.settleWaitMs(Thermal.PAUSED))
    }

    @Test
    fun remarksFallBackToTheOldQuietSwitchThenFollowTheSavedChoice() {
        assertEquals(WatchRemarks.CHANGES, WatchRemarks.fromStored(null, false))
        assertEquals(WatchRemarks.IMPORTANT, WatchRemarks.fromStored(null, true))
        assertEquals(WatchRemarks.ASK, WatchRemarks.fromStored("ask", true))
        assertEquals(WatchRemarks.CHANGES, WatchRemarks.fromStored("junk", false))
    }

    @Test
    fun onlyWhenIAskSendsNothingUnlessWatchQuietlyWasSaid() {
        assertFalse(WatchRemarks.sendsFrames(WatchRemarks.ASK, quiet = false))
        assertTrue(WatchRemarks.sendsFrames(WatchRemarks.ASK, quiet = true))
        assertTrue(WatchRemarks.sendsFrames(WatchRemarks.IMPORTANT, quiet = true))
        assertTrue(WatchRemarks.sendsFrames(WatchRemarks.CHANGES, quiet = false))
        assertEquals("Watching. I'll only speak when you ask.", WatchRemarks.confirmation(WatchRemarks.ASK, false))
        assertEquals("Watching quietly. I'll only speak up for something important.", WatchRemarks.confirmation(WatchRemarks.ASK, true))
    }

    @Test
    fun sessionLineCarriesFramesKeptCostThermalAndBatteryDrop() {
        val st = SessionStats(startMs = 0L, batteryAtStart = 80)
        st.cost(0.01); st.cost(0.02); st.keptStill(); st.keptStill()
        st.thermal(1); st.thermal(3); st.thermal(2)
        assertEquals("session: 20min frames=14 kept=2 cost=$0.0300 thermal peak=3 battery=74% (-3.0%/10min)", st.line(20 * 60_000L, 74, 14))
        assertTrue(st.line(30_000L, 80, 0).endsWith("(-?%/10min)"))
    }

    @Test
    fun sessionLineCountsLiveBoxesSceneFallbacksLossesAndComparisonsOnlyOnceUsed() {
        val st = SessionStats(startMs = 0L, batteryAtStart = 80)
        assertTrue(!st.line(60_000L, 80, 0).contains("live="))
        st.liveFollow(); st.liveFollow(); st.sceneFollow(); st.liveLost(); st.compared(); st.reacquired(); st.reacquired()
        assertTrue(st.line(60_000L, 80, 0).endsWith("live=2 scene=1 lost=1 compares=1 reacquired=2"))
    }
}

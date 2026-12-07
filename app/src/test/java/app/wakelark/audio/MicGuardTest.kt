package app.wakelark.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MicGuardTest {
    private val silent = -120f      // digital silence
    private val deadHiss = -85f     // 2026-11-05 13:55:50 peak
    private val quietRoom = -62f    // a working mic's floor
    private val speech = -35f

    @Before fun clean() { MicGuardState.clearAll() }

    /** Feeds one chunk every 100 ms from t=0 and returns the time of the first SILENT, or null. */
    private fun firstSilentAt(levels: (Int) -> Float, chunks: Int, watching: (Int) -> Boolean = { true }, g: MicGuard = MicGuard()): Long? {
        for (i in 0 until chunks) if (g.add(levels(i), watching(i), i * 100L) == MicGuard.Verdict.SILENT) return i * 100L
        return null
    }

    @Test fun digitalSilenceIsDeadAfterTheWindow() = assertEquals(MicGuard.SILENT_MS, firstSilentAt({ silent }, 100))
    @Test fun deadHissBelowTheFloorIsDeadToo() = assertEquals(MicGuard.SILENT_MS, firstSilentAt({ deadHiss }, 100))
    @Test fun aWorkingMicInAQuietRoomIsNeverFlagged() = assertEquals(null, firstSilentAt({ quietRoom }, 400))
    @Test fun oneChunkOfSpeechInsideTheWindowProvesItAliveForGood() {
        assertEquals(null, firstSilentAt({ if (it == 20) speech else silent }, 400))
    }
    @Test fun aChunkJustAboveTheThresholdCounts() = assertEquals(null, firstSilentAt({ if (it == 10) MicGuard.SILENT_PEAK_DB + 0.5f else silent }, 400))
    @Test fun aChunkAtTheThresholdDoesNot() = assertEquals(MicGuard.SILENT_MS, firstSilentAt({ MicGuard.SILENT_PEAK_DB }, 100))

    @Test fun theCountStartsWhenTheRouteIsHeldNotBefore() {
        // Not watching for the first 3 s (link not up): the 5 s run starts at 3.0 s.
        val at = firstSilentAt({ silent }, 200, watching = { it >= 30 })
        assertEquals(3_000L + MicGuard.SILENT_MS, at)
    }

    @Test fun leavingTheRouteClearsTheCount() {
        val g = MicGuard()
        for (i in 0 until 40) g.add(silent, true, i * 100L)
        assertEquals(MicGuard.Verdict.WATCHING, g.add(silent, false, 4_000L))
        // Held again: a fresh 5 s.
        var first: Long? = null
        for (i in 41 until 200) if (g.add(silent, true, i * 100L) == MicGuard.Verdict.SILENT) { first = i * 100L; break }
        assertEquals(4_100L + MicGuard.SILENT_MS, first)
    }

    @Test fun silentIsReportedOnceThenWaitsForAReset() {
        val g = MicGuard()
        var n = 0
        for (i in 0 until 300) if (g.add(silent, true, i * 100L) == MicGuard.Verdict.SILENT) n++
        assertEquals(1, n)
        g.reset()
        for (i in 0 until 300) if (g.add(silent, true, 40_000L + i * 100L) == MicGuard.Verdict.SILENT) n++
        assertEquals(2, n)
    }

    @Test fun theLogLineAndReasonAreTheOnesTheCardChecks() {
        assertEquals("MicGuard device mic silent -> phone mic", MicGuard.LOG_LINE)
        assertEquals("device mic was silent", MicGuard.REASON)
        assertEquals("Device mic silent", MicGuard.BADGE)
        assertFalse(MicGuard.LOG_LINE.contains('—'))
    }

    // -- which device, until when --

    @Test fun aFlaggedDeviceStaysFlaggedWhileConnected() {
        MicGuardState.flag("example-car", 1L)
        assertTrue(MicGuardState.isSilent("example-car"))
        assertEquals(emptyList<String>(), MicGuardState.onConnected(listOf("example-car", "buds")))
        assertTrue(MicGuardState.isSilent("example-car"))
        assertTrue(MicGuardState.anySilent())
    }

    @Test fun itIsForgivenWhenItLeavesSoTheNextConnectTriesTheDeviceMicAgain() {
        MicGuardState.flag("example-car", 1L)
        assertEquals(listOf("example-car"), MicGuardState.onConnected(listOf("buds")))
        assertFalse(MicGuardState.isSilent("example-car"))
        assertFalse(MicGuardState.anySilent())
    }

    /** 2026-11-14 23:50 to 2026-11-15 11:48: the mark outlived a night and a reconnect because the service was down for both. */
    @Test fun everyMarkIsDroppedWhenTheServiceStopsAndTheIdsAreReported() {
        MicGuardState.flag("example-car", 1L); MicGuardState.flag("buds", 2L)
        assertEquals(setOf("example-car", "buds"), MicGuardState.clearAll().toSet())
        assertFalse(MicGuardState.anySilent())
        assertEquals(emptyList<String>(), MicGuardState.clearAll())
        // The car is already connected when the service comes back: it is tried on its own mic again.
        assertEquals(emptyList<String>(), MicGuardState.onConnected(listOf("example-car")))
        assertFalse(MicGuardState.isSilent("example-car"))
    }

    // -- what the rest of the app does with the flag --

    @Test fun silentMovesAutoToThePhoneMicWithTheReason() {
        val d = MicRule.decide(MicOverride.AUTO, deviceMicConnected = true, calibratedMic = null, calibratedAtMs = null, silent = true)
        assertEquals(MicDecision(Mic.PHONE, MicWhy.SILENT), d)
        assertEquals("device mic was silent", d.whyText { "x" })
        assertEquals("Phone mic", d.micLabel)
    }

    @Test fun silentBeatsACalibrationAndTheDeviceOverride() {
        assertEquals(Mic.PHONE, MicRule.decide(MicOverride.AUTO, true, Mic.DEVICE, 5L, silent = true).mic)
        assertEquals(Mic.PHONE, MicRule.decide(MicOverride.DEVICE, true, null, null, silent = true).mic)
    }

    @Test fun withoutTheFlagNothingChanges() {
        assertEquals(MicDecision(Mic.DEVICE, MicWhy.DEFAULT), MicRule.decide(MicOverride.AUTO, true, null, null))
        assertEquals(MicDecision(Mic.PHONE, MicWhy.SET_BY_YOU), MicRule.decide(MicOverride.PHONE, true, null, null, silent = true))
        assertEquals(MicDecision(Mic.PHONE, MicWhy.DEFAULT), MicRule.decide(MicOverride.AUTO, false, null, null, silent = true))
    }

    @Test fun theBadgeNamesIt() {
        val line = RouteStatus.line(RouteStatus.State("Example Car", Mic.PHONE, deviceSilent = true))
        assertEquals("Example Car · Phone mic · Device mic silent", line)
    }
}

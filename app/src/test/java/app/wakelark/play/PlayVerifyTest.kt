package app.wakelark.play

import app.wakelark.play.PlayVerify.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayVerifyTest {
    private val PAUSED = 2
    private val STOPPED = 1
    private val NONE = 0

    @Test fun playingIsDoneAtOnce() = assertEquals(Step.DONE, PlayVerify.next(500, PlayVerify.STATE_PLAYING, sentPlay = false, canSeeSessions = true))
    @Test fun bufferingAndConnectingCountAsStarting() {
        assertEquals(Step.DONE, PlayVerify.next(4_000, PlayVerify.STATE_BUFFERING, false, true))
        assertEquals(Step.DONE, PlayVerify.next(4_000, PlayVerify.STATE_CONNECTING, false, true))
    }
    @Test fun withoutNotificationAccessTheRequestIsTakenAsSent() = assertEquals(Step.DONE, PlayVerify.next(9_000, null, false, canSeeSessions = false))
    @Test fun earlyNotPlayingWaits() {
        assertEquals(Step.WAIT, PlayVerify.next(1_000, PAUSED, false, true))
        assertEquals(Step.WAIT, PlayVerify.next(2_900, STOPPED, false, true))
    }
    @Test fun notPlayingAfterSettleSendsPlayOnce() {
        assertEquals(Step.SEND_PLAY, PlayVerify.next(PlayVerify.SEND_PLAY_AT_MS, PAUSED, false, true))
        assertEquals(Step.SEND_PLAY, PlayVerify.next(4_000, NONE, false, true))
        assertEquals(Step.WAIT, PlayVerify.next(4_500, PAUSED, true, true))
    }
    @Test fun noSessionYetKeepsWaitingUntilTheDeadline() {
        assertEquals(Step.WAIT, PlayVerify.next(3_500, null, false, true))
        assertEquals(Step.WAIT, PlayVerify.next(6_000, null, false, true))
        assertEquals(Step.GIVE_UP, PlayVerify.next(PlayVerify.GIVE_UP_AT_MS, null, false, true))
    }
    @Test fun stillNotPlayingAfterThePlayGivesUp() = assertEquals(Step.GIVE_UP, PlayVerify.next(7_000, PAUSED, true, true))
    @Test fun lateStartAtTheDeadlineStillCountsAsPlaying() = assertEquals(Step.DONE, PlayVerify.next(7_000, PlayVerify.STATE_PLAYING, true, true))
    @Test fun givingUpLineIsPlainAndHasNoEmDash() {
        val app = PlayApp("com.example.music", "Example Music", null, handlesSearch = true, hasLauncher = true)
        val l = PlayReport.notPlaying(app)
        assertEquals("Example Music didn't start playing. Tap play in the app.", l)
    }

    // v52: the 17:02 and 17:09 failure. YouTube Music answered playFromSearch with state 7 and a bare play resumed its old queue.
    private val ERROR = 7

    @Test fun aSearchInErrorFallsBackToTheIntentNeverToABarePlay() {
        assertEquals(Step.FALLBACK_INTENT, PlayVerify.next(3_000, ERROR, sentPlay = false, canSeeSessions = true, isSearch = true))
        assertEquals(Step.FALLBACK_INTENT, PlayVerify.next(1_000, ERROR, false, true, isSearch = true))
        // an error state left over from before the request is not believed at once
        assertEquals(Step.WAIT, PlayVerify.next(500, ERROR, false, true, isSearch = true))
    }

    @Test fun aSearchThatIsPausedOrStoppedAtSettleTimeUsesTheIntentToo() {
        assertEquals(Step.FALLBACK_INTENT, PlayVerify.next(3_000, PAUSED, false, true, isSearch = true))
        assertEquals(Step.FALLBACK_INTENT, PlayVerify.next(3_000, STOPPED, false, true, isSearch = true))
        assertEquals(Step.WAIT, PlayVerify.next(2_000, PAUSED, false, true, isSearch = true))
    }

    @Test fun aBarePlayIsStillRightForPlayAnything() {
        assertEquals(Step.SEND_PLAY, PlayVerify.next(3_000, PAUSED, false, true, isSearch = false))
        assertEquals(Step.SEND_PLAY, PlayVerify.next(3_000, ERROR, false, true, isSearch = false))
    }

    @Test fun neverSendPlayForASearchAtAnyTimeOrState() {
        for (t in 0L..12_000L step 250L) for (st in listOf<Int?>(null, 0, 1, 2, 3, 6, 7, 8)) for (fb in listOf<Long?>(null, 1_000L, 3_000L)) for (mm in listOf(false, true)) {
            assertTrue("t=$t st=$st fb=$fb", PlayVerify.next(t, st, false, true, isSearch = true, fellBackAtMs = fb, mismatch = mm) != Step.SEND_PLAY)
        }
    }

    @Test fun theFallbackIsSentOnceThenTheVerdictWaitsForIt() {
        assertEquals(Step.WAIT, PlayVerify.next(4_000, ERROR, false, true, isSearch = true, fellBackAtMs = 1_000L))
        assertEquals(Step.GIVE_UP, PlayVerify.next(6_500, ERROR, false, true, isSearch = true, fellBackAtMs = 1_000L))
        // a fallback sent late still gets its time
        assertEquals(Step.WAIT, PlayVerify.next(6_500, PAUSED, false, true, isSearch = true, fellBackAtMs = 5_000L))
        assertEquals(Step.GIVE_UP, PlayVerify.next(9_000, PAUSED, false, true, isSearch = true, fellBackAtMs = 5_000L))
        assertEquals(Step.DONE, PlayVerify.next(6_000, PlayVerify.STATE_PLAYING, false, true, isSearch = true, fellBackAtMs = 3_500L))
    }

    @Test fun playingTheWrongItemIsRetriedOnceThenSaid() {
        assertEquals(Step.WAIT, PlayVerify.next(2_000, PlayVerify.STATE_PLAYING, false, true, isSearch = true, mismatch = true))
        assertEquals(Step.FALLBACK_INTENT, PlayVerify.next(3_000, PlayVerify.STATE_PLAYING, false, true, isSearch = true, mismatch = true))
        assertEquals(Step.WAIT, PlayVerify.next(5_000, PlayVerify.STATE_PLAYING, false, true, isSearch = true, fellBackAtMs = 3_000L, mismatch = true))
        assertEquals(Step.WRONG_ITEM, PlayVerify.next(7_000, PlayVerify.STATE_PLAYING, false, true, isSearch = true, fellBackAtMs = 3_000L, mismatch = true))
        // playing the asked item, or a play-anything request, is done
        assertEquals(Step.DONE, PlayVerify.next(1_000, PlayVerify.STATE_PLAYING, false, true, isSearch = true, mismatch = false))
        assertEquals(Step.DONE, PlayVerify.next(1_000, PlayVerify.STATE_PLAYING, false, true, isSearch = false, mismatch = true))
    }

    @Test fun askedItemMatchesArtistTitleAndAlbumWords() {
        assertEquals(true, PlayVerify.askedItem("Nelly's greatest hits", "Hot in Herre", "Nelly", "Nellyville"))
        assertEquals(true, PlayVerify.askedItem("hot in herre", "Hot In Herre", "Nelly", null))
        assertEquals(false, PlayVerify.askedItem("Nelly's greatest hits", "Some Old Track", "Another Artist", "Another Album"))
        // cannot be told: no metadata, or a query of only generic words
        assertEquals(null, PlayVerify.askedItem("Nelly's greatest hits", null, null, null))
        assertEquals(null, PlayVerify.askedItem("greatest hits", "Anything", "Anyone", null))
    }

    @Test fun stateTraceLogsChangesOnlyAndOnlyForThirtySeconds() {
        // the 7 s on, 1 s off loop of 17:09 to 17:11
        val t = PlayStateTrace()
        val lines = mutableListOf<String>()
        var ms = 0L
        var playing = true
        while (ms < 40_000L) {
            val state = if (playing) 3 else 2
            t.record(ms, state)?.let { lines += it }
            ms += 500L
            if (ms % 8_000L == 7_000L) playing = false
            if (ms % 8_000L == 0L) playing = true
        }
        assertTrue(lines.first().contains("state=3"))
        assertTrue(lines.size in 4..9)
        assertTrue("nothing after 30 s", lines.none { it.substringAfter("t=").substringBefore("s ").toDouble() >= 30.0 })
        assertEquals(lines.size - 1, t.changes)
        assertEquals(null, PlayStateTrace().record(31_000L, 3))
    }
}

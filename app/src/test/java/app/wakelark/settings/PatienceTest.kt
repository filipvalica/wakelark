package app.wakelark.settings

import app.wakelark.stt.EndpointPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PatienceTest {
    @Test
    fun normalIsTheAppDefaultsExactly() {
        // SettingsManager defaults: reply window 15 s, send delay 2500 ms, mid-answer pause EndpointPolicy's.
        val n = Patience.NORMAL
        assertEquals(15, n.replyWindowSeconds)
        assertEquals(2500L, n.sendWaitMs)
        assertEquals(EndpointPolicy.DEFAULT_ANSWER_PAUSE_MS, n.answerPauseMs)
    }

    @Test
    fun valuesMapToPresetsAndBack() {
        for (p in Patience.entries) {
            assertEquals(p, Patience.fromValues(p.replyWindowSeconds, p.sendWaitMs, p.answerPauseMs))
        }
        assertEquals(Patience.QUICK, Patience.fromValues(10, 1500, 1200))
        assertEquals(Patience.RELAXED, Patience.fromValues(25, 3500, 3500))
        assertEquals(Patience.NORMAL, Patience.fromValues(15, 2500, 2500))
    }

    @Test
    fun theOldNormalAndRelaxedMoveToTheNewPause() {
        // v61: an install on the old numbers keeps its preset name instead of reading Custom.
        assertEquals(2500L, Patience.movedPauseMs(15, 2500, 1800))
        assertEquals(3500L, Patience.movedPauseMs(25, 3500, 3000))
        assertNull(Patience.movedPauseMs(10, 1500, 1200))   // Quick did not change
        assertNull(Patience.movedPauseMs(15, 2500, 2000))   // hand-set: left alone
        assertEquals(Patience.NORMAL, Patience.fromValues(15, 2500, Patience.movedPauseMs(15, 2500, 1800)!!))
    }

    @Test
    fun anyOtherCombinationIsCustom() {
        assertNull(Patience.fromValues(15, 2500, 2000))
        assertNull(Patience.fromValues(20, 2500, 1800))
        assertNull(Patience.fromValues(15, 3000, 1800))
        assertEquals("Custom", Patience.summary(null))
        assertEquals("Quick", Patience.summary(Patience.QUICK))
    }

    @Test
    fun presetsGetLongerFromQuickToRelaxed() {
        val q = Patience.QUICK; val n = Patience.NORMAL; val r = Patience.RELAXED
        assertTrue(q.replyWindowSeconds < n.replyWindowSeconds && n.replyWindowSeconds < r.replyWindowSeconds)
        assertTrue(q.sendWaitMs < n.sendWaitMs && n.sendWaitMs < r.sendWaitMs)
        assertTrue(q.answerPauseMs < n.answerPauseMs && n.answerPauseMs < r.answerPauseMs)
    }

    @Test
    fun theLineUnderEachChoiceCarriesTheRealNumbers() {
        assertEquals("A 2.5 s pause ends your turn (0.9 s after a few words), 2.5 s more when a sentence trails off, 15 s to start talking", Patience.NORMAL.numbers)
        assertEquals("A 1.2 s pause ends your turn (0.7 s after a few words), 1.5 s more when a sentence trails off, 10 s to start talking", Patience.QUICK.numbers)
        assertEquals("A 3.5 s pause ends your turn (1.2 s after a few words), 3.5 s more when a sentence trails off, 25 s to start talking", Patience.RELAXED.numbers)
    }

    @Test
    fun presetValuesFitTheSliders() {
        // Slider grids: reply window 5 s steps in 5..30, send delay 0.5 s steps in 0.5..5, pause 0.1 s steps in 1..4 (v61).
        for (p in Patience.entries) {
            assertTrue(p.replyWindowSeconds in 5..30 && p.replyWindowSeconds % 5 == 0)
            assertTrue(p.sendWaitMs in 500..5000 && p.sendWaitMs % 500 == 0L)
            assertTrue(p.answerPauseMs in 1000..4000 && p.answerPauseMs % 100 == 0L)
        }
    }

    @Test
    fun normalKeepsTodaysQuickCommandWaitAndShortPhraseRule() {
        assertEquals(EndpointPolicy.SHORT_GRACE_MS, Patience.NORMAL.quickCommandWaitMs)
        assertEquals(app.wakelark.stt.UtteranceHeuristics.MIN_COMPLETE_WORDS, Patience.NORMAL.shortPhraseWords)
        assertEquals(Patience.NORMAL, Patience.effective(null))
        assertEquals(Patience.QUICK, Patience.effective(Patience.QUICK))
    }

    @Test
    fun quickCommandWaitAndShortPhraseRuleGrowFromQuickToRelaxed() {
        assertTrue(Patience.QUICK.quickCommandWaitMs < Patience.NORMAL.quickCommandWaitMs && Patience.NORMAL.quickCommandWaitMs < Patience.RELAXED.quickCommandWaitMs)
        assertTrue(Patience.QUICK.shortPhraseWords < Patience.NORMAL.shortPhraseWords && Patience.NORMAL.shortPhraseWords < Patience.RELAXED.shortPhraseWords)
    }

    @Test
    fun theWaitsReachTheDecisions() {
        // Three words: a fragment for Normal and Relaxed, sent at once for Quick.
        val three = "turn it up"
        assertTrue(app.wakelark.stt.UtteranceHeuristics.looksUnfinished(three, Patience.NORMAL.shortPhraseWords))
        assertEquals(false, app.wakelark.stt.UtteranceHeuristics.looksUnfinished(three, Patience.QUICK.shortPhraseWords))
        assertEquals(0L, app.wakelark.stt.UtteranceHeuristics.continuationWaitMs(three, 2500L, Patience.QUICK.shortPhraseWords))
        assertEquals(2500L, app.wakelark.stt.UtteranceHeuristics.continuationWaitMs(three, 2500L, Patience.NORMAL.shortPhraseWords))
        // A complete command waits the preset's short grace.
        assertEquals(700L, EndpointPolicy.graceMs("take a photo", 1000L, 1200L, shortGraceMs = Patience.QUICK.quickCommandWaitMs))
        assertEquals(EndpointPolicy.SHORT_GRACE_MS, EndpointPolicy.graceMs("take a photo", 1000L, 1800L))
    }
}

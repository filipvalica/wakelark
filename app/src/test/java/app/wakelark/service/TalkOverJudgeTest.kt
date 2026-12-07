package app.wakelark.service

import app.wakelark.service.TalkOverConfirm.BurstEnd
import app.wakelark.service.TalkOverJudge.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The judge's state machine on a fake clock and a fake timer queue; the decisions themselves are TalkOverConfirmTest's. */
class TalkOverJudgeTest {
    private class Host : TalkOverJudge.Host {
        var t = 1_000L
        var words = false
        var speechBegan = 0L
        var held = true
        var disarms = 0
        val verdicts = mutableListOf<Verdict>()
        private val timers = mutableListOf<Triple<Runnable, Long, Int>>()   // runnable, due, order
        override fun now() = t
        override fun post(r: Runnable, delayMs: Long) { timers += Triple(r, t + delayMs, timers.size) }
        override fun cancel(r: Runnable) { timers.removeAll { it.first === r } }
        override fun heardWords() = words
        override fun lastSpeechBeginMs() = speechBegan
        override fun holdsReply() = held
        override fun disarm() { disarms++ }
        override fun onVerdict(v: Verdict) { verdicts += v }
        val pending get() = timers.size
        /** Advances the clock, running every timer that comes due, in due order. */
        fun advance(ms: Long) {
            val end = t + ms
            while (true) {
                val next = timers.filter { it.second <= end }.minByOrNull { it.second } ?: break
                timers.remove(next); t = maxOf(t, next.second); next.first.run()
            }
            t = end
        }
    }

    private val hook: () -> Unit = {}
    private fun judge(h: Host) = TalkOverJudge(h)

    @Test fun noWordsResumesAfterTheWindowAndHandsBackTheSetAsideHook() {
        val h = Host(); val j = judge(h)
        j.startProbation(true, hook)
        assertTrue(j.probationActive)
        h.advance(TalkOverConfirm.WINDOW_MS)
        val v = h.verdicts.single() as Verdict.Resume
        assertFalse(v.repeatIsStop)
        assertSame(hook, v.hook)
        assertFalse(j.probationActive)
        assertEquals(0, h.pending)
    }

    @Test fun wordsCommitAndNothingResumes() {
        val h = Host(); val j = judge(h)
        j.startProbation(true, hook)
        h.advance(300); h.words = true
        j.commit()
        assertEquals(listOf<Verdict>(Verdict.Commit), h.verdicts)
        assertEquals(0, h.pending)
        j.commit()                                                       // nothing being confirmed: no second verdict
        assertEquals(1, h.verdicts.size)
    }

    @Test fun theTimerCommitsWhenWordsAreHeldAtACheck() {
        val h = Host(); val j = judge(h)
        j.startProbation(true, hook)
        h.words = true
        h.advance(TalkOverConfirm.WINDOW_MS)
        assertEquals(listOf<Verdict>(Verdict.Commit), h.verdicts)
    }

    @Test fun speechWithoutWordsExtendsOnceThenResumes() {
        val h = Host(); val j = judge(h)
        j.startProbation(true, hook)
        h.speechBegan = h.t + 100
        h.advance(TalkOverConfirm.WINDOW_MS)
        assertEquals(Verdict.Extended(TalkOverConfirm.MAX_WAIT_MS - TalkOverConfirm.WINDOW_MS), h.verdicts.single())
        assertTrue(j.probationActive)
        h.advance(TalkOverConfirm.MAX_WAIT_MS - TalkOverConfirm.WINDOW_MS)
        assertTrue(h.verdicts.last() is Verdict.Resume)
    }

    @Test fun noHeldReplyOrNoConfirmStartsNoWindowAndKeepsNoHook() {
        val h = Host(); val j = judge(h)
        h.held = false
        j.startProbation(true, hook)
        assertFalse(j.probationActive)
        h.held = true
        j.startProbation(false, hook)
        assertFalse(j.probationActive)
        assertEquals(0, h.pending)
    }

    @Test fun aSecondWordlessTalkOverSoonAfterAResumeIsAStop() {
        val h = Host(); val j = judge(h)
        j.markNoiseResumed()
        h.advance(1_000)
        j.startProbation(true, hook)
        h.advance(TalkOverConfirm.WINDOW_MS)
        assertTrue((h.verdicts.single() as Verdict.Resume).repeatIsStop)
        j.clearNoiseResume()
        assertNull(j.sinceNoiseResume())
    }

    @Test fun lateWordsKeepTheInterruptionOnlyInsideTheirWindowAndOnlyOnce() {
        val h = Host(); val j = judge(h)
        assertFalse(j.keepLateWords("stop"))                             // never resumed
        j.markReplyResumed()
        h.advance(200)
        assertTrue(j.keepLateWords("stop"))
        assertFalse(j.keepLateWords("  "))
        assertEquals(200L, j.takeLateWordsMs())
        assertFalse(j.keepLateWords("stop"))                             // the stamp is spent
        j.markReplyResumed()
        h.advance(TalkOverConfirm.LATE_WORDS_MS + 1)
        assertFalse(j.keepLateWords("stop"))
    }

    @Test fun clearKeepsTheResumeStamps() {
        val h = Host(); val j = judge(h)
        j.markNoiseResumed(); j.markReplyResumed()
        j.startProbation(true, hook)
        j.clear()
        assertEquals(0L, j.sinceNoiseResume())
        assertTrue(j.keepLateWords("stop"))
    }

    @Test fun aBurstVerdictWaitsForSpeakingDoneThenIsApplied() {
        val h = Host(); val j = judge(h)
        j.startBurst(hook)
        assertFalse(j.probationActive)
        j.onBurst(BurstEnd.STOP)
        assertEquals(1, h.disarms)
        assertTrue(h.verdicts.isEmpty())                                 // the voice has not finished stopping
        assertTrue(j.speakingDone())
        assertEquals(listOf<Verdict>(Verdict.BurstEnded(BurstEnd.STOP, hook)), h.verdicts)
        assertFalse(j.speakingDone())                                    // the burst is spent
    }

    @Test fun aBurstVerdictAfterSpeakingDoneIsAppliedAtOnceAndTheFirstWins() {
        val h = Host(); val j = judge(h)
        j.startBurst(hook)
        assertTrue(j.speakingDone())
        j.onBurst(BurstEnd.NOISE)
        assertEquals(listOf<Verdict>(Verdict.BurstEnded(BurstEnd.NOISE, hook)), h.verdicts)
        j.onBurst(BurstEnd.WAKE)                                         // no burst left
        assertEquals(1, h.verdicts.size)
        assertEquals(1, h.disarms)
    }

    @Test fun aSecondVerdictOnTheSameBurstIsIgnored() {
        val h = Host(); val j = judge(h)
        j.startBurst(hook)
        j.onBurst(BurstEnd.NOISE)
        j.onBurst(BurstEnd.STOP)
        assertEquals(1, h.disarms)
        j.speakingDone()
        assertEquals(BurstEnd.NOISE, (h.verdicts.single() as Verdict.BurstEnded).end)
    }

    @Test fun aVerdictWithNoSpeakingDoneIsAppliedAfter400Ms() {
        val h = Host(); val j = judge(h)
        j.startBurst(hook)
        j.onBurst(BurstEnd.WAKE)
        h.advance(399); assertTrue(h.verdicts.isEmpty())
        h.advance(1)
        assertEquals(listOf<Verdict>(Verdict.BurstEnded(BurstEnd.WAKE, hook)), h.verdicts)
    }

    @Test fun noVerdictInTimeIsASentence() {
        val h = Host(); val j = judge(h)
        j.startBurst(hook)
        h.advance(TalkOverConfirm.BURST_TIMEOUT_MS)
        assertEquals(Verdict.BurstNoVerdict, h.verdicts.first())
        assertEquals(1, h.disarms)
        assertTrue(j.speakingDone())
        assertEquals(BurstEnd.LONG, (h.verdicts.last() as Verdict.BurstEnded).end)
    }

    @Test fun clearCancelsBothTimers() {
        val h = Host(); val j = judge(h)
        j.startBurst(hook); j.clear()
        j.startProbation(true, hook); j.clear()
        assertEquals(0, h.pending)
        assertTrue(h.verdicts.isEmpty())
    }

    @Test fun startingATriggerDropsTheEarlierOne() {
        val h = Host(); val j = judge(h)
        j.startProbation(true, hook)
        j.startBurst(hook)
        assertFalse(j.probationActive)
        assertEquals(1, h.pending)                                       // only the burst timeout
    }
}

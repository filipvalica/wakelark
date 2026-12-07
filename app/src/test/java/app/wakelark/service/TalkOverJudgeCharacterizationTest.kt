package app.wakelark.service

import app.wakelark.service.SourceGuard.fn
import app.wakelark.service.SourceGuard.src
import app.wakelark.service.TalkOverConfirm.Burst
import app.wakelark.service.TalkOverConfirm.BurstEnd
import app.wakelark.service.TalkOverConfirm.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Characterization of the talk-over judge before it moves out of VoiceService (row 392, refactor 1).
 * The pure half is a table over TalkOverConfirm; the stateful half (the six fields and two timers,
 * which only VoiceService owns) is pinned as source guards. When the refactor moves the fields,
 * these guards are the list of what the new class must do, and the table tests must stay green unchanged.
 *
 * Not covered, so the refactor cannot lean on this file for it: the real timers (Handler order and
 * delays), the wake listener's onBurst feed, ttsEngine.stop() running the speaking-done path, and
 * the recognizer's own partials. Those need the wake bench and a drive.
 */
class TalkOverJudgeCharacterizationTest {
    private val vs = src("service/VoiceService.kt")
    private val judge = src("service/TalkOverJudge.kt")   // v72: the fields and timers moved here; the service acts on its verdicts

    // -- the confirm window: one check of the timer --------------------------------------------

    @Test fun confirmWindowTable() {
        // since, words, speechBegan, extendedOnce, sinceLastResume -> step
        fun s(since: Long, words: Boolean, began: Boolean, ext: Boolean, resume: Long?) = TalkOverConfirm.step(since, words, began, ext, resume)
        assertEquals(Step.Commit, s(100, true, false, false, null))
        assertEquals(Step.Commit, s(1_900, true, true, true, 500))           // words win at any time and over a repeat
        assertEquals(Step.Recheck(600), s(600, false, false, false, null))    // re-armed to the window's end
        assertEquals(Step.Recheck(1), s(1_199, false, true, false, 100))
        assertEquals(Step.Resume(false), s(1_200, false, false, false, null))
        assertEquals(Step.Extend(800), s(1_200, false, true, false, null))   // speech began, no words yet
        assertEquals(Step.Extend(700), s(1_300, false, true, false, null))
        assertEquals(Step.Resume(false), s(2_000, false, true, true, null))  // after the one extension
        assertEquals(Step.Resume(false), s(1_200, false, true, true, null))  // extension already used
        assertEquals(Step.Resume(false), s(2_000, false, true, false, null)) // past the 2 s cap
        assertEquals(Step.Resume(true), s(1_200, false, false, false, 0))    // a second wordless talk-over inside 4 s
        assertEquals(Step.Resume(true), s(1_200, false, false, false, TalkOverConfirm.REPEAT_STOP_MS))
        assertEquals(Step.Resume(false), s(1_200, false, false, false, TalkOverConfirm.REPEAT_STOP_MS + 1))
        assertEquals(Step.Resume(false), s(1_200, false, false, false, -1))
        assertEquals(Step.Extend(800), s(1_200, false, true, false, 1_000))  // the extension comes before the repeat check
    }

    @Test fun aWholeWindowReplay() {
        // Trigger at 0, speech begins, no words: wait to 1200, extend to 2000, resume; a second trigger 3.9 s later is a stop.
        var extended = false
        val first = TalkOverConfirm.step(1_200, false, true, extended, null)
        assertEquals(Step.Extend(800), first)
        extended = true
        assertEquals(Step.Resume(false), TalkOverConfirm.step(2_000, false, true, extended, null))
        // The service sets noiseResumedAt at that resume; the next window asks 3.9 s later.
        assertEquals(Step.Resume(true), TalkOverConfirm.step(1_200, false, false, false, 3_900))
    }

    // -- the burst: judged by the wake listener before the recognizer ----------------------------

    @Test fun burstTable() {
        // sinceTrigger, lastVoice -> WAIT / SHORT / LONG
        assertEquals(Burst.WAIT, TalkOverConfirm.burst(0, 0))
        assertEquals(Burst.WAIT, TalkOverConfirm.burst(150, 0))
        assertEquals(Burst.SHORT, TalkOverConfirm.burst(200, 0))
        assertEquals(Burst.WAIT, TalkOverConfirm.burst(699, 699))
        assertEquals(Burst.WAIT, TalkOverConfirm.burst(899, 700))
        assertEquals(Burst.SHORT, TalkOverConfirm.burst(900, 700))
        assertEquals(Burst.LONG, TalkOverConfirm.burst(710, 701))            // still talking past 700 ms: a sentence, at once
        assertEquals(Burst.LONG, TalkOverConfirm.burst(5_000, 4_000))
    }

    @Test fun shortBurstVerdictTable() {
        assertEquals(BurstEnd.STOP, TalkOverConfirm.shortEnd("stop", "hey_isaac"))
        assertEquals(BurstEnd.WAKE, TalkOverConfirm.shortEnd("hey_isaac", "hey_isaac"))
        assertEquals(BurstEnd.NOISE, TalkOverConfirm.shortEnd("", "hey_isaac"))
        assertEquals(BurstEnd.NOISE, TalkOverConfirm.shortEnd("other", "hey_isaac"))
    }

    @Test fun noiseVerdictBecomesStopOnlyOnASecondShortSoundInFourSeconds() {
        // applyBurstEnd(NOISE): repeatIsStop(sinceNoiseResume()) -> stop, else resume and stamp noiseResumedAt.
        assertFalse(TalkOverConfirm.repeatIsStop(null))                      // first noise: resume
        assertTrue(TalkOverConfirm.repeatIsStop(2_900))                      // 2026-11-13 18:42:17
        assertFalse(TalkOverConfirm.repeatIsStop(4_001))
        // STOP, WAKE and LONG never ask: see applyBurstEndBranches below.
    }

    @Test fun theHookComesBackOnlyIfNoneWasSetMeanwhile() {
        val saved: () -> Unit = {}
        val newer: () -> Unit = {}
        assertEquals(saved, TalkOverConfirm.restoreHook(null, saved))
        assertEquals(newer, TalkOverConfirm.restoreHook(newer, saved))
        assertEquals(null, TalkOverConfirm.restoreHook<() -> Unit>(null, null))
    }

    @Test fun lateWordsAndTimeouts() {
        assertTrue(TalkOverConfirm.keepLateWords(0, true, "stop"))
        assertFalse(TalkOverConfirm.keepLateWords(1_501, true, "stop"))
        assertFalse(TalkOverConfirm.keepLateWords(10, false, "stop"))        // talkOverResumedAt == 0 means no resume
        assertFalse(TalkOverConfirm.keepLateWords(-1, true, "stop"))
        assertFalse(TalkOverConfirm.keepLateWords(10, true, "  "))
        assertEquals(1_500L, TalkOverConfirm.BURST_TIMEOUT_MS)
    }

    // -- the six fields and two timers, as VoiceService uses them today ---------------------------

    @Test fun clearTalkOverProbationResetsFiveFieldsAndBothTimersButNotTheResumeStamps() {
        val body = fn(judge, "clear")
        for (x in listOf("burst = null", "talkOverProbationAt = 0L", "talkOverHook = null", "talkOverExtended = false",
            "cancel(burstRunnable)", "cancel(talkOverConfirmRunnable)")) assertTrue(x, body.contains(x))
        // noiseResumedAt and talkOverResumedAt outlive the probation: the next trigger reads them.
        assertFalse(body.contains("noiseResumedAt"))
        assertFalse(body.contains("talkOverResumedAt"))
    }

    @Test fun resumeStampsAreSetOnlyWhereTheReplyResumesAndClearedWhereItIsStopped() {
        // Counted over every source file: since the split, HeldReply, BargeIn and CallHold also hold the judge.
        val all = java.io.File("src/main/java/app/wakelark").walk().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        val stamp = Regex("talkOverJudge\\.markNoiseResumed\\(\\)")
        assertEquals(2, stamp.findAll(all).count())  // confirm window resume and burst NOISE resume
        assertTrue(stamp.containsMatchIn(fn(src("service/TalkOver.kt"), "applyBurstEnd")))
        assertTrue(fn(vs, "pauseHeldReply").contains("talkOverJudge.clearNoiseResume()"))
        assertTrue(fn(src("service/TalkOver.kt"), "stopFromRepeatedNoise").contains("talkOverJudge.clearNoiseResume()"))
        assertEquals(1, Regex("talkOverJudge\\.markReplyResumed\\(\\)").findAll(all).count())
        assertTrue(fn(judge, "markNoiseResumed").contains("noiseResumedAt = host.now()"))
        assertTrue(fn(judge, "clearNoiseResume").contains("noiseResumedAt = 0L"))
        assertTrue(fn(judge, "markReplyResumed").contains("talkOverResumedAt = host.now()"))
        assertTrue(fn(src("service/TalkOver.kt"), "keepLateTalkOver").contains("talkOverJudge.takeLateWordsMs()"))
        assertTrue(fn(judge, "takeLateWordsMs").contains("talkOverResumedAt = 0L"))
    }

    @Test fun theConfirmTimerSetsTheResumeStampAfterTheReplyResumes() {
        val timer = src("service/TalkOver.kt").sliceAfter("fun onTalkOverVerdict(").sliceBefore("fun stopFromRepeatedNoise(")
        assertTrue(timer.indexOf("resumeHeldReply()") in 1 until timer.indexOf("talkOverJudge.markReplyResumed()"))
        // A repeat with a held reply stops it and returns before any stamp; a repeat with nothing held falls through and stamps.
        assertTrue(timer.indexOf("if (repeat && hasHeldReply)") < timer.indexOf("stopFromRepeatedNoise()"))
        assertTrue(timer.indexOf("stopFromRepeatedNoise()") < timer.indexOf("talkOverJudge.markNoiseResumed()"))
        // The hook is read before the probation is cleared (in the judge), then set back only when a reply is held to resume.
        val resume = judge.sliceAfter("is TalkOverConfirm.Step.Resume ->").sliceBefore("} }")
        assertTrue(resume.indexOf("val hook = talkOverHook") < resume.indexOf("clear()"))
        assertTrue(resume.indexOf("clear()") < resume.indexOf("Verdict.Resume(step.repeatIsStop, hook)"))
        assertTrue(timer.contains("restoreHook(conv.afterSpeaking, v.hook)"))
        assertTrue(timer.contains("afterSpeaking = hook"))
        assertTrue(judge.contains("talkOverExtended = true"))
    }

    @Test fun applyBurstEndBranches() {
        // The hook is read first, the probation cleared second (in the judge), then one branch per verdict (here).
        val first = fn(judge, "applyBurstEnd")
        assertTrue(first.indexOf("val hook = talkOverHook") < first.indexOf("clear()"))
        assertTrue(first.indexOf("clear()") < first.indexOf("Verdict.BurstEnded(end, hook)"))
        val body = fn(src("service/TalkOver.kt"), "applyBurstEnd")
        val long = body.sliceAfter("BurstEnd.LONG ->").sliceBefore("BurstEnd.NOISE ->")
        assertTrue(long.contains("talkOverJudge.startProbation(true, hook)"))
        assertTrue(fn(judge, "startProbation").contains("talkOverHook = hook"))
        assertTrue(long.contains("startFollowUpListening()"))
        val noise = body.sliceAfter("BurstEnd.NOISE ->").sliceBefore("BurstEnd.STOP ->")
        assertTrue(noise.contains("TalkOverConfirm.repeatIsStop(talkOverJudge.sinceNoiseResume())"))
        assertTrue(noise.contains("stopFromRepeatedNoise()"))
        assertTrue(noise.contains("afterSpeaking = TalkOverConfirm.restoreHook(conv.afterSpeaking, hook)"))
        assertTrue(noise.contains("resumeHeldReply()"))
        val stop = body.sliceAfter("BurstEnd.STOP ->").sliceBefore("BurstEnd.WAKE ->")
        assertTrue(stop.contains("appendUserMessage(\"Stop\")"))
        assertTrue(stop.contains("pauseHeldReply()"))
        assertFalse(stop.contains("keepListening"))                           // a spoken "stop" goes back to the wake word
        val wake = body.sliceAfter("BurstEnd.WAKE ->")
        assertTrue(wake.contains("startFollowUpListening()"))
        assertFalse(wake.contains("resumeHeldReply"))
    }

    @Test fun theBargeInNoiseStopKeepsTheReplyPausedAndReopensTheMic() {
        // v70: two wordless talk-overs within 4 s say "Stop" in the chat, stamp cleared, reply held, mic opens for his next words.
        val stop = fn(src("service/TalkOver.kt"), "stopFromRepeatedNoise")
        assertTrue(stop.contains("appendUserMessage(\"Stop\")"))
        assertTrue(stop.contains("pauseHeldReply(keepListening = true)"))
        val pause = fn(vs, "pauseHeldReply")
        assertTrue(pause.contains("pausedByUser = true"))
        assertTrue(pause.indexOf("talkOverJudge.clear()") in 0 until pause.indexOf("pausedByUser = true"))
        val reopen = pause.indexOf("if (keepListening && voiceModeEnabled) { startFollowUpListening(); return }")
        assertTrue(reopen > 0)
        // The reopen returns before the "Paused" chat line, the pause chirp and the return to the wake word.
        assertTrue(reopen < pause.indexOf("Paused. Say"))
        assertTrue(reopen < pause.indexOf("tone(paused)"))
        assertTrue(reopen < pause.indexOf("returnToWakeWordListening"))
        // The default (a spoken stop) takes the other path.
        assertTrue(pause.contains("keepListening: Boolean = false") || vs.contains("fun pauseHeldReply(keepListening: Boolean = false)"))
    }

    @Test fun triggerSetsUpEitherTheBurstJudgeOrTheConfirmWindow() {
        val body = fn(src("service/TalkOver.kt"), "onBargeIn")
        val judge = body.sliceAfter("if (judge) {").sliceBefore("} else {")
        assertTrue(judge.contains("talkOverJudge.startBurst(hook)"))
        val burstSetup = fn(this.judge, "startBurst")
        assertTrue(burstSetup.contains("burst = Burst()"))
        assertTrue(burstSetup.contains("talkOverHook = hook"))
        assertTrue(burstSetup.contains("post(burstRunnable, TalkOverConfirm.BURST_TIMEOUT_MS)"))
        val other = body.sliceAfter("} else {").sliceBefore("if (!conv.replyHeld && conv.streamingJob")
        assertTrue(other.contains("talkOverJudge.startProbation(confirm, hook)"))
        // only a probation can resume, so only then does the hook wait
        val probation = fn(this.judge, "startProbation")
        assertTrue(probation.indexOf("if (!confirm || !host.holdsReply()) return") < probation.indexOf("talkOverHook = hook"))
        // The judge needs a held reply, the confirm flag and a listening on-device engine.
        assertTrue(body.contains("val judge = confirm && hasHeldReply && "))
        assertTrue(body.contains("it.onBurst != null && it.isListening"))
    }

    @Test fun burstTimeoutTreatsNoVerdictAsASentenceAndALateVerdictIsAppliedAnyway() {
        val timer = judge.sliceAfter("val burstRunnable = Runnable {").sliceBefore("/** A talk-over only holds")
        assertTrue(timer.contains("if (end != null) { applyBurstEnd(end); return@Runnable }"))
        assertTrue(timer.contains("onBurst(TalkOverConfirm.BurstEnd.LONG)"))
        val on = fn(judge, "onBurst")
        assertTrue(on.contains("if (b.end != null) return"))                  // the first verdict wins
        assertTrue(on.contains("if (b.speakingDone) applyBurstEnd(end) else host.post(burstRunnable, 400L)"))
        // The speaking-done path (startFollowUpListening) marks the burst and applies a verdict that arrived first.
        assertTrue(fn(vs, "startFollowUpListening").contains("if (talkOverJudge.speakingDone()) return"))
        val done = fn(judge, "speakingDone")
        assertTrue(done.contains("b.speakingDone = true"))
        assertTrue(done.contains("b.end?.let { applyBurstEnd(it) }"))
    }

    @Test fun commitAndLateWordsAreTheOtherTwoExits() {
        assertTrue(fn(judge, "commit").contains("clear()"))
        val late = fn(src("service/TalkOver.kt"), "keepLateTalkOver")
        for (x in listOf("holdReply()", "talkOverJudge.clear()", "afterSpeaking = { host.onUtterance(raw) }", "ttsEngine.stop()")) assertTrue(x, late.contains(x))
    }
}

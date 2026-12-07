package app.wakelark.service

/**
 * The talk-over judge: the state and the two timers behind a talk-over trigger, moved out of VoiceService
 * unchanged (v72). A trigger starts either a confirm window ([startProbation]: words commit the hold, silence
 * resumes the reply) or a burst the wake listener is judging ([startBurst]). The decisions are TalkOverConfirm's;
 * this class holds what they read and write, and hands every outcome to [Host.onVerdict], which VoiceService
 * acts on. Everything runs on the main thread (the host's handler), as the fields did in the service.
 */
class TalkOverJudge(private val host: Host) {
    interface Host {
        fun now(): Long
        fun post(r: Runnable, delayMs: Long)
        fun cancel(r: Runnable)
        fun heardWords(): Boolean
        fun lastSpeechBeginMs(): Long
        fun holdsReply(): Boolean
        fun disarm()
        fun onVerdict(v: Verdict)
    }

    sealed interface Verdict {
        /** Words arrived in the confirm window: the interruption is kept. */
        object Commit : Verdict
        /** Speech under way, no words yet: the window was extended by [ms]. */
        data class Extended(val ms: Long) : Verdict
        /** The window ended with no words. [hook] is the reply's end-of-turn hook that was set aside. */
        data class Resume(val repeatIsStop: Boolean, val hook: (() -> Unit)?) : Verdict
        /** No verdict from the wake listener in time; the burst is now judged as a sentence. */
        object BurstNoVerdict : Verdict
        /** A burst was judged. [hook] is the set-aside end-of-turn hook. */
        data class BurstEnded(val end: TalkOverConfirm.BurstEnd, val hook: (() -> Unit)?) : Verdict
    }

    /** elapsedRealtime of a talk-over hold still waiting for words; 0 = none. */
    private var talkOverProbationAt = 0L
    private var talkOverExtended = false
    /** The reply's end-of-turn hook, set aside while a talk-over is confirmed; restored if the reply resumes. */
    private var talkOverHook: (() -> Unit)? = null
    /** elapsedRealtime of the last talk-over resumed as noise or no words; 0 = none (TalkOverConfirm.repeatIsStop). */
    private var noiseResumedAt = 0L
    /** elapsedRealtime of the last talk-over that resumed for lack of words; 0 = none (TalkOverConfirm.keepLateWords). */
    private var talkOverResumedAt = 0L

    /** A talk-over burst the wake listener is judging; null = none. [speakingDone]: the stopped voice's speaking-done has run (it opens the mic, so the verdict waits for it). */
    private class Burst { var speakingDone = false; var end: TalkOverConfirm.BurstEnd? = null }
    private var burst: Burst? = null

    private val talkOverConfirmRunnable: Runnable = object : Runnable { override fun run() {
        if (talkOverProbationAt == 0L) return
        val now = host.now()
        val since = now - talkOverProbationAt
        when (val step = TalkOverConfirm.step(since, host.heardWords(), host.lastSpeechBeginMs() > talkOverProbationAt, talkOverExtended, sinceNoiseResume())) {
            TalkOverConfirm.Step.Commit -> commit()
            is TalkOverConfirm.Step.Recheck -> host.post(this, step.inMs)
            is TalkOverConfirm.Step.Extend -> {
                talkOverExtended = true
                host.onVerdict(Verdict.Extended(step.ms))
                host.post(this, step.ms)
            }
            is TalkOverConfirm.Step.Resume -> {
                val hook = talkOverHook
                clear()
                host.onVerdict(Verdict.Resume(step.repeatIsStop, hook))
            }
        }
    } }

    /** No verdict in BURST_TIMEOUT_MS: treat it as speech. A verdict with no speaking-done after 400 ms (a parked timer hook took that path): apply it anyway. */
    private val burstRunnable = Runnable {
        val b = burst ?: return@Runnable
        val end = b.end
        if (end != null) { applyBurstEnd(end); return@Runnable }
        host.onVerdict(Verdict.BurstNoVerdict)
        onBurst(TalkOverConfirm.BurstEnd.LONG)
    }

    /** A talk-over only holds the reply; words commit it, silence within the window resumes it (no cue). */
    fun startProbation(confirm: Boolean, hook: (() -> Unit)?) {
        clear()
        if (!confirm || !host.holdsReply()) return
        talkOverProbationAt = host.now()
        host.post(talkOverConfirmRunnable, TalkOverConfirm.WINDOW_MS)
        // Only a talk-over still being confirmed can resume the reply, so only then does the hook wait.
        talkOverHook = hook
    }

    /** A confirm window is open. */
    val probationActive: Boolean get() = talkOverProbationAt != 0L

    /** The wake listener judges this trigger's burst; the recognizer waits for [onBurst]. */
    fun startBurst(hook: (() -> Unit)?) {
        clear()
        burst = Burst()
        talkOverHook = hook
        host.post(burstRunnable, TalkOverConfirm.BURST_TIMEOUT_MS)
    }

    /** The wake listener's verdict on the burst. The first one wins. */
    fun onBurst(end: TalkOverConfirm.BurstEnd) {
        val b = burst ?: return
        if (b.end != null) return
        host.cancel(burstRunnable)
        host.disarm()
        b.end = end
        if (b.speakingDone) applyBurstEnd(end) else host.post(burstRunnable, 400L)
    }

    /** The stopped voice's speaking-done ran. True = a burst is being judged and the verdict, not the mic, decides what comes next. */
    fun speakingDone(): Boolean {
        val b = burst ?: return false
        b.speakingDone = true
        b.end?.let { applyBurstEnd(it) }
        return true
    }

    private fun applyBurstEnd(end: TalkOverConfirm.BurstEnd) {
        val hook = talkOverHook
        clear()
        host.onVerdict(Verdict.BurstEnded(end, hook))
    }

    /** Words heard: the interruption is kept. No-op with nothing being confirmed. */
    fun commit() {
        if (talkOverProbationAt == 0L) return
        clear()
        host.onVerdict(Verdict.Commit)
    }

    /** Drops the probation, the burst and both timers. Not the resume stamps: the next trigger reads them. */
    fun clear() {
        burst = null
        host.cancel(burstRunnable)
        talkOverProbationAt = 0L
        talkOverHook = null
        talkOverExtended = false
        host.cancel(talkOverConfirmRunnable)
    }

    fun sinceNoiseResume(): Long? = noiseResumedAt.takeIf { it != 0L }?.let { host.now() - it }
    fun markNoiseResumed() { noiseResumedAt = host.now() }
    fun clearNoiseResume() { noiseResumedAt = 0L }

    /** Set after the reply resumes: stopping the recognizer there can flush words said inside the window. */
    fun markReplyResumed() { talkOverResumedAt = host.now() }
    fun keepLateWords(heard: String): Boolean = TalkOverConfirm.keepLateWords(host.now() - talkOverResumedAt, talkOverResumedAt != 0L, heard)
    /** Ms since the resume, and the stamp is spent. */
    fun takeLateWordsMs(): Long { val ms = host.now() - talkOverResumedAt; talkOverResumedAt = 0L; return ms }
}

package app.wakelark.service

import app.wakelark.timers.TimerVoice
import app.wakelark.tts.AndroidTtsEngine
import app.wakelark.ui.ChatHistoryManager
import app.wakelark.util.AppLogger
import app.wakelark.wakeword.KwsWakeWordEngine
import app.wakelark.wakeword.WakeWordEngine

/**
 * What happens when the user speaks over a reply: the barge-in itself (hold the rest, stop the
 * voice), a "stop" heard on the wake listener, and the [TalkOverJudge] verdicts (words heard, a
 * short noise, a repeated noise, words that came after the reply resumed). The judge keeps the
 * state and the timers; this acts on what it decides. Arming the listener is [BargeIn].
 */
class TalkOver(private val conv: Conversation, private val host: Host) {

    /** Engines and helpers are read on use: the service creates them in onCreate, after this helper may exist. */
    interface Host {
        val wakeWordEngine: WakeWordEngine
        val tts: AndroidTtsEngine
        val chatHistory: ChatHistoryManager
        val timers: TimerVoice
        val talkOverJudge: TalkOverJudge
        val held: HeldReply
        val bargeIn: BargeIn
        /** A spoken media key waiting on the reply's end: a barge-in sends it at once. */
        var pendingMediaSend: OnceAction?
        fun pauseHeldReply(keepListening: Boolean = false)
        fun startFollowUpListening()
        fun onUtterance(raw: String)
        fun stopProcessingTickLoop()
    }

    private val wakeWordEngine get() = host.wakeWordEngine
    private val ttsEngine get() = host.tts
    private val chatHistoryManager get() = host.chatHistory
    private val timers get() = host.timers
    private val talkOverJudge get() = host.talkOverJudge
    private val held get() = host.held
    private val bargeIn get() = host.bargeIn
    private val hasHeldReply get() = held.hasHeldReply

    fun onTalkOverVerdict(v: TalkOverJudge.Verdict) {
        when (v) {
            TalkOverJudge.Verdict.Commit -> AppLogger.i(TAG, "Talk-over: words heard, interruption kept")
            is TalkOverJudge.Verdict.Extended -> AppLogger.i(TAG, "Talk-over: speech under way, no words yet — waiting ${v.ms}ms more")
            is TalkOverJudge.Verdict.Resume -> {
                val repeat = v.repeatIsStop
                AppLogger.i(TAG, if (repeat) "Talk-over: no words again within ${TalkOverConfirm.REPEAT_STOP_MS} ms — treated as \"stop\"" else "Talk-over: no words, resumed")
                val hook = TalkOverConfirm.restoreHook(conv.afterSpeaking, v.hook)
                if (repeat && hasHeldReply) {
                    stopFromRepeatedNoise()
                    return
                }
                talkOverJudge.markNoiseResumed()
                if (hasHeldReply) {
                    // The reply carries on, so the end-of-turn hook it had still applies.
                    conv.afterSpeaking = hook
                    held.resumeHeldReply()
                    // Set after resumeHeldReply: stopping the recognizer there can flush words said inside the window.
                    talkOverJudge.markReplyResumed()
                }
            }
            TalkOverJudge.Verdict.BurstNoVerdict ->
                AppLogger.w(TAG, "Talk-over burst: no verdict in ${TalkOverConfirm.BURST_TIMEOUT_MS} ms — treating it as speech")
            is TalkOverJudge.Verdict.BurstEnded -> applyBurstEnd(v.end, v.hook)
        }
    }

    /** A second noise or wordless talk-over soon after the last one is a "stop" (TalkOverConfirm.repeatIsStop). */
    fun stopFromRepeatedNoise() {
        talkOverJudge.clearNoiseResume()
        chatHistoryManager.appendUserMessage("Stop")
        // The user spoke over the reply twice, so they have something to say. If the pause went to the wake
        // word, the words said next would go unheard. The reply stays paused; the mic opens for them.
        host.pauseHeldReply(keepListening = true)
    }

    /**
     * Words from the confirm window arrived just after the reply resumed: stop it again, as a
     * kept talk-over would have, and treat the words as what the user said. The reply stays held,
     * and the words run once the voice has stopped, the same order a kept talk-over follows.
     */
    fun keepLateTalkOver(raw: String) {
        val ms = talkOverJudge.takeLateWordsMs()
        AppLogger.i(TAG, "Talk-over: words came ${ms}ms after the resume — interruption kept")
        bargeIn.disarmBargeIn()
        timers.timerAnnouncer.bargeIn()
        held.holdReply()
        talkOverJudge.clear()
        if (!conv.replyHeld && conv.streamingJob?.isActive == true) {
            conv.streamingJob?.cancel()
            AppLogger.i(TAG, "Barge-in: reply stream cancelled")
        }
        host.stopProcessingTickLoop()
        // The speaking-done path runs this hook instead of reopening the mic.
        conv.afterSpeaking = { host.onUtterance(raw) }
        try { ttsEngine.stop() } catch (_: Exception) { }
    }

    fun applyBurstEnd(end: TalkOverConfirm.BurstEnd, hook: (() -> Unit)?) {
        when (end) {
            // A sentence: the recognizer and the confirm window.
            TalkOverConfirm.BurstEnd.LONG -> {
                talkOverJudge.startProbation(true, hook)
                host.startFollowUpListening()
            }
            // Short and no stop word or wake phrase: a bump or a cough, so carry on at once.
            TalkOverConfirm.BurstEnd.NOISE -> if (TalkOverConfirm.repeatIsStop(talkOverJudge.sinceNoiseResume())) {
                AppLogger.i(TAG, "Talk-over: second short sound within ${TalkOverConfirm.REPEAT_STOP_MS} ms — treated as \"stop\"")
                stopFromRepeatedNoise()
            } else {
                AppLogger.i(TAG, "Talk-over: short sound, no stop word — resumed")
                talkOverJudge.markNoiseResumed()
                conv.afterSpeaking = TalkOverConfirm.restoreHook(conv.afterSpeaking, hook)
                held.resumeHeldReply()
            }
            // "Stop": what a spoken "stop" does over a reply (ReplyHold.PAUSE).
            TalkOverConfirm.BurstEnd.STOP -> {
                AppLogger.i(TAG, "Talk-over: heard \"stop\" — reply stopped")
                chatHistoryManager.appendUserMessage("Stop")
                host.pauseHeldReply()
            }
            // The wake phrase: listen, with the cue.
            TalkOverConfirm.BurstEnd.WAKE -> {
                AppLogger.i(TAG, "Barge-in: wake phrase heard (after a talk-over trigger)")
                host.startFollowUpListening()
            }
        }
    }

    /** "Stop" decoded over a reply with no talk-over burst open yet: stop it as a judged "stop" does (pause, chirp, wake word). */
    fun onStopKeyword() {
        AppLogger.i(TAG, "Barge-in: \"stop\" heard over the reply")
        onBargeIn("stop keyword", confirm = true)
        talkOverJudge.onBurst(TalkOverConfirm.BurstEnd.STOP)
    }

    /** "Hey Isaac" or talking over the assistant's reply: stop talking and listen. The rest is held. */
    fun onBargeIn(source: String, confirm: Boolean = false) {
        // Name the source: "wake phrase heard" for a talk-over hides whether a "Hey Google"
        // woke the app or the mic heard speech over the reply.
        AppLogger.i(TAG, "Barge-in: $source while speaking — stopping the reply")
        // Talking over a timer line keeps the hook that waited behind it (a promised call, a
        // queued look): it runs after the barge-in turn, see TimerAnnouncer.bargeIn. Talking
        // over a normal reply still drops its hook.
        val hook = conv.afterSpeaking
        conv.afterSpeaking = null
        host.pendingMediaSend?.run()
        host.pendingMediaSend = null
        timers.timerAnnouncer.bargeIn()
        held.holdReply()
        // A talk-over over a held reply keeps the wake listener on to judge the burst (TalkOverJudge.onBurst); the
        // recognizer waits for the verdict. Over a message announcement (nothing held) it goes to the recognizer as before.
        val judge = confirm && hasHeldReply && (wakeWordEngine as? KwsWakeWordEngine)?.let { it.onBurst != null && it.isListening } == true
        if (judge) {
            talkOverJudge.startBurst(hook)
        } else {
            bargeIn.disarmBargeIn()
            talkOverJudge.startProbation(confirm, hook)
        }
        if (!conv.replyHeld && conv.streamingJob?.isActive == true) {
            conv.streamingJob?.cancel()
            AppLogger.i(TAG, "Barge-in: reply stream cancelled")
        }
        host.stopProcessingTickLoop()
        // Stopping the voice runs the speaking-done path, which opens the mic for a reply.
        try { ttsEngine.stop() } catch (_: Exception) { }
    }

    companion object {
        private const val TAG = "VoiceService"
    }
}

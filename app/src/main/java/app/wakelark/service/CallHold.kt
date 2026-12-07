package app.wakelark.service

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import app.wakelark.audio.CallState
import app.wakelark.audio.ConversationAudio
import app.wakelark.ui.ChatHistoryManager
import app.wakelark.tts.AndroidTtsEngine
import app.wakelark.util.AppLogger
import app.wakelark.wakeword.WakeWordEngine

/**
 * A phone call during a conversation: the reply being said is held ([HeldReply]), the mic and voice stop,
 * and when the call is over one short line asks whether to carry on. Also picks a held reply up again when
 * the headset or the car comes back. The rules are in [Interruptions] and [ReplyHold].
 */
class CallHold(private val context: Context, private val conv: Conversation, private val cueHandler: Handler, private val host: Host) {

    /** Engines are read on use: the service creates them in onCreate, after this helper may exist. */
    interface Host {
        val tts: AndroidTtsEngine
        val wakeWordEngine: WakeWordEngine
        val chatHistory: ChatHistoryManager
        val held: HeldReply
        val interruptions: Interruptions
        val blockedByCall: MutableList<String>
        val convGen: ConversationGen
        val voiceModeEnabled: Boolean
        fun dropQueuedDirectives(why: String)
        fun returnToWakeWordListening()
        fun dropPendingTurn()
        fun stopProcessingTickLoop()
        fun stopSttQuietly()
        fun maybeAnnounce(): Boolean
        fun startFollowUpListening()
        fun speakLocal(text: String)
        fun endConversation()
    }

    private val ttsEngine get() = host.tts
    private val wakeWordEngine get() = host.wakeWordEngine
    private val chatHistoryManager get() = host.chatHistory
    private val held get() = host.held
    private val interruptions get() = host.interruptions
    private val blockedByCall get() = host.blockedByCall
    private val convGen get() = host.convGen
    private val voiceModeEnabled get() = host.voiceModeEnabled
    private val hasHeldReply get() = held.hasHeldReply

    fun abortForCall(why: String) {
        AppLogger.i(TAG, "A call has the audio ($why) — stopping the reply and the mic")
        if (holdForCall()) {
            host.dropQueuedDirectives("A call")
            ConversationAudio.release(context, leaveMode = true, why = "a call has the audio")
            host.returnToWakeWordListening()
            watchForCallEnd()
            return
        }
        host.dropPendingTurn()
        // The call owns the audio mode now; only the communication device and the focus are ours to give back.
        ConversationAudio.release(context, leaveMode = true, why = "a call has the audio")
        host.returnToWakeWordListening()
    }

    /**
     * A call took the audio while a reply was being said or still coming: keep the unsaid part (and let the stream
     * keep filling it), stop the voice and the mic, and mark the hold so the call's end offers to carry on. False
     * when there was nothing to keep (the caller then drops the turn as before).
     */
    private fun holdForCall(): Boolean {
        val unsaid = ttsEngine.unspoken()
        val had = hasHeldReply || unsaid.isNotEmpty() || blockedByCall.isNotEmpty() || conv.streamingJob?.isActive == true
        if (!had) return false
        val holdExisted = conv.replyHeld
        if (!conv.replyHeld) held.holdReply()
        synchronized(blockedByCall) {
            if (ReplyHold.addBlocked(conv.heldReply, blockedByCall.toList(), conv.replyLog, holdExisted)) conv.replyHeld = true
            blockedByCall.clear()
        }
        if (!conv.replyHeld) return false
        conv.pausedByUser = true  // a call's hold waits for an explicit yes; silence must not restart it
        interruptions.interrupted(Interruptions.Reason.CALL, SystemClock.elapsedRealtime())
        host.stopProcessingTickLoop()
        host.stopSttQuietly()
        if (ttsEngine.state.value is AndroidTtsEngine.State.Speaking) {
            conv.afterSpeaking = {}
            try { ttsEngine.stop() } catch (_: Exception) { }
        }
        AppLogger.i(TAG, "Reply held for the call: ${conv.heldReply.size} sentences")
        return true
    }

    private var watchingCallEnd = false
    private val callOverRunnable: Runnable = object : Runnable {
        override fun run() {
            if (CallState.inCall(context)) { cueHandler.postDelayed(this, CALL_POLL_MS); return }
            watchingCallEnd = false
            cueHandler.postDelayed(convGen.guard { offerCarryOn() }.asRunnable(), CALL_END_GRACE_MS)
        }
    }

    private fun watchForCallEnd() {
        if (watchingCallEnd) return
        watchingCallEnd = true
        cueHandler.postDelayed(callOverRunnable, CALL_POLL_MS)
    }

    /** The call is over: one short line, then listen for yes or no. */
    private fun offerCarryOn() {
        if (CallState.inCall(context) || !voiceModeEnabled) { if (CallState.inCall(context)) watchForCallEnd(); return }
        if (interruptions.callEnded(hasHeldReply)) askCarryOn()
    }

    /**
     * The held reply is the open thread, so the carry-on question comes first; a timer, alert or text that waited
     * for the call is said when that thread ends (owner 2026-11-30, reversing 2026-11-29's announcement-first).
     */
    fun askCarryOn() {
        conv.carryOnAfterConversation = false
        // Nothing to carry on after all: what waited behind the question is said now.
        if (!voiceModeEnabled || !hasHeldReply) { if (voiceModeEnabled && !conv.isVoiceActive) host.maybeAnnounce(); return }
        if (conv.isVoiceActive) {
            conv.carryOnAfterConversation = true
            AppLogger.i(TAG, "Call ended — the carry-on question waits for the current conversation")
            return
        }
        AppLogger.i(TAG, "Call ended — asking whether to carry on with the held reply")
        ConversationAudio.acquire(context)
        conv.isVoiceActive = true
        conv.turnInFlight = true
        try { wakeWordEngine.stop() } catch (_: Exception) { }
        conv.carryOnOffered = true
        chatHistoryManager.appendAssistantMessage(Interruptions.CARRY_ON_LINE)
        cueHandler.postDelayed(convGen.guard {
            conv.afterSpeaking = { host.startFollowUpListening() }
            host.speakLocal(Interruptions.CARRY_ON_LINE)
        }.asRunnable(), 1200L)
    }

    /** The headset or the car is back and the reply was held for it: carry on from the held sentence. */
    fun resumeHeldFromIdle(why: String) {
        if (conv.isVoiceActive || !hasHeldReply || CallState.inCall(context) || !voiceModeEnabled) return
        AppLogger.i(TAG, "Resuming the held reply: $why")
        ConversationAudio.acquire(context)
        conv.isVoiceActive = true
        conv.turnInFlight = true
        try { wakeWordEngine.stop() } catch (_: Exception) { }
        cueHandler.postDelayed(convGen.guard { if (hasHeldReply) held.resumeHeldReply() else host.endConversation() }.asRunnable(), 1500L)
    }

    companion object {
        private const val TAG = "VoiceService"
        const val CALL_POLL_MS = 3_000L
        /** After a call ends, let the call audio route settle before speaking. */
        const val CALL_END_GRACE_MS = 2_000L
    }
}

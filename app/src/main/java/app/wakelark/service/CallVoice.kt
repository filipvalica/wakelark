package app.wakelark.service

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import app.wakelark.audio.ConversationAudio
import app.wakelark.calls.CallFlow
import app.wakelark.calls.Dialer
import app.wakelark.commands.CommandClaim
import app.wakelark.commands.PhoneCommand
import app.wakelark.settings.AssistantName
import app.wakelark.setup.PermissionAsk
import app.wakelark.texts.TextReplyFlow
import app.wakelark.ui.ChatHistoryManager
import app.wakelark.util.AppLogger
import app.wakelark.wakeword.WakeWordEngine

/**
 * Calls by voice: "call Natalie" and "text Natalie saying ..." through [CallFlow] (the read-back,
 * the choice between numbers, the countdown), then the dial or the SMS; and an incoming call
 * announced by name into the earbuds or car. A call that interrupts a conversation is [CallHold].
 */
class CallVoice(private val context: Context, private val conv: Conversation, private val cueHandler: Handler, private val host: Host) {

    /** Engines are read on use: the service creates them in onCreate, after this helper may exist. */
    interface Host {
        val wakeWordEngine: WakeWordEngine
        val chatHistory: ChatHistoryManager
        val callFlow: CallFlow
        val textFlow: TextReplyFlow
        val permissions: PermissionAsk
        val directiveLog: DirectiveResult
        val convGen: ConversationGen
        val callHold: CallHold
        val voiceModeEnabled: Boolean
        fun beginResult(kind: String)
        fun speakLocal(text: String)
        fun speakLocal(text: String, isPrivate: Boolean)
        fun closeFollowUpWindow()
        fun returnToWakeWordListening()
        fun cancelWithTone()
        fun endConversation()
    }

    private val wakeWordEngine get() = host.wakeWordEngine
    private val chatHistoryManager get() = host.chatHistory
    private val callFlow get() = host.callFlow
    private val textFlow get() = host.textFlow
    private val permissions get() = host.permissions
    private val directiveLog get() = host.directiveLog
    private val convGen get() = host.convGen
    private val callHold get() = host.callHold
    private val voiceModeEnabled get() = host.voiceModeEnabled

    /** "Call Natalie", the answer to "which one?", the 3 s window, or "Answer?". True if handled here. */
    fun handleCallStep(text: String, on: (PhoneCommand) -> Boolean): Boolean {
        val idle = callFlow.state == CallFlow.State.IDLE
        // A leading renamed name reads as "isaac" ("hey Max call Dan"), as "hey isaac" always
        // did; a trailing one is kept, since it may be the contact or part of the text's words.
        val parse = AssistantName.forParsing(text, AssistantName.current, trailing = false)
        // "Call Dan tonight" dictated as a text reply is the reply, not a call.
        if (idle && (textFlow.state != TextReplyFlow.State.IDLE || !CommandClaim.startsCallFlow(parse, on))) return false
        if (idle) host.beginResult("call")
        if (idle && !Dialer.canRead(context)) {
            val say = permissions.askPermissionNow(app.wakelark.setup.JustInTime.Feature.CONTACTS)
            chatHistoryManager.appendUserMessage(text, fromTexts = true)
            chatHistoryManager.appendAssistantMessage(say, fromTexts = true)
            host.speakLocal(say)
            return true
        }
        val before = callFlow.state
        val step = callFlow.handle(if (idle) parse else text)
        if (callFlow.state != before) AppLogger.i(TAG, "Calls: $before -> ${callFlow.state}")
        when (step) {
            is CallFlow.Step.Say -> {
                chatHistoryManager.appendUserMessage(text, fromTexts = true)
                chatHistoryManager.appendAssistantMessage(step.text, fromTexts = true)
                host.speakLocal(step.text)
            }
            is CallFlow.Step.Countdown -> {
                chatHistoryManager.appendUserMessage(text, fromTexts = true)
                chatHistoryManager.appendAssistantMessage(step.text, fromTexts = true)
                conv.callCountdown = true
                conv.countdownDeadline = 0L
                host.speakLocal(step.text)
            }
            is CallFlow.Step.Dial -> {
                chatHistoryManager.appendUserMessage(text, fromTexts = true)
                dialNow(step)
            }
            is CallFlow.Step.SendText -> {
                chatHistoryManager.appendUserMessage(text, fromTexts = true)
                sendNewText(step)
            }
            CallFlow.Step.Answer -> {
                chatHistoryManager.appendUserMessage(text, fromTexts = true)
                chatHistoryManager.appendAssistantMessage("Answering.", fromTexts = true)
                host.closeFollowUpWindow()
                // The call needs the earbuds: let go of them first, then answer.
                host.returnToWakeWordListening()
                cueHandler.postDelayed({ Dialer.answer(context, cueHandler) { ok -> if (!ok) AppLogger.w(TAG, "Calls: could not answer") } }, 300L)
            }
            CallFlow.Step.Cancelled -> {
                chatHistoryManager.appendUserMessage(text, fromTexts = true)
                chatHistoryManager.appendAssistantMessage("Cancelled.", fromTexts = true)
                host.closeFollowUpWindow()
                host.cancelWithTone()
            }
            CallFlow.Step.NotMine -> { if (idle) directiveLog.cancel(); return false }
        }
        return true
    }

    /** "Text Natalie saying ...": an SMS to her number, after the read-back and countdown. */
    fun sendNewText(t: CallFlow.Step.SendText) {
        val ok = Dialer.sendSms(context, t.number, t.body)
        val say = if (ok) "Sent." else if (!Dialer.canSms(context))
            permissions.askPermissionNow(app.wakelark.setup.JustInTime.Feature.SMS) else "I couldn't send that. Nothing was sent."
        chatHistoryManager.appendAssistantMessage(say, fromTexts = true)
        conv.turnInFlight = true
        if (ok) conv.afterSpeaking = { host.endConversation() }
        host.speakLocal(say)
    }

    fun dialNow(dial: CallFlow.Step.Dial) {
        if (!Dialer.canCall(context)) {
            val say = permissions.askPermissionNow(app.wakelark.setup.JustInTime.Feature.CALL)
            chatHistoryManager.appendAssistantMessage(say, fromTexts = true)
            conv.turnInFlight = true
            host.speakLocal(say)
            return
        }
        AppLogger.i(TAG, "Calls: dialling")
        directiveLog.finish("Calling.", ok = true)
        // Release the earbuds before dialling so the call gets them; the call gate keeps
        // the app quiet until it ends.
        host.returnToWakeWordListening()
        cueHandler.postDelayed({
            if (!Dialer.place(context, dial.number)) {
                AppLogger.w(TAG, "Calls: the call did not go through")
            }
        }, 400L)
    }

    /**
     * A call is ringing: "Call from Natalie. Answer?" into the earbuds or car. Needs a headset,
     * like texts: on the speaker the ringtone drowns the answer and the room hears the name.
     */
    fun announceCall(caller: String) {
        if (!voiceModeEnabled) return
        if (conv.isVoiceActive && (conv.turnInFlight || conv.inContinuation || conv.heardWordsThisUtterance)) {
            AppLogger.i(TAG, "Incoming call not announced: a turn is in progress")
            return
        }
        // The same ring announces once. Decided before the headset is taken: returning after acquire() left
        // the hold with nothing to release it.
        val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        val now = SystemClock.elapsedRealtime()
        if (CallAnnounce.alreadyAnnounced(now, lastCallAnnounceAt, am.mode == android.media.AudioManager.MODE_RINGTONE)) return
        ConversationAudio.acquire(context)
        if (!ConversationAudio.holding) {
            AppLogger.i(TAG, "Incoming call not announced: no earbuds connected")
            return
        }
        // The user's call: say who is calling, then let go. He picks up
        // with the earbuds, the car or the phone; the spoken "Answer?" and the voice answer
        // are gone. The dialer re-posts its notification while ringing, so one announcement
        // per ring.
        lastCallAnnounceAt = now
        // A number with no name would be read as one big quantity; say so instead.
        val say = callFlow.incoming(if (caller.any { it.isLetter() }) caller else "").removeSuffix(" Answer?")
        callFlow.reset()
        AppLogger.i(TAG, "Announcing an incoming call (name only)")
        chatHistoryManager.appendAssistantMessage(say, fromTexts = true)
        conv.turnInFlight = true
        conv.isVoiceActive = true
        conv.callAnnounceActive = true
        try { wakeWordEngine.stop() } catch (_: Exception) { }
        cueHandler.postDelayed(convGen.guard {
            // Answered in the 600 ms before the line: do not talk into the call.
            if (CallAnnounce.answeredDuringLine(true, am.mode)) { callHold.abortForCall("call answered before the announcement"); return@guard }
            conv.afterSpeaking = { host.returnToWakeWordListening() }
            host.speakLocal(say, isPrivate = true)
        }.asRunnable(), 600L)
    }
    private var lastCallAnnounceAt = 0L

    companion object {
        private const val TAG = "VoiceService"
    }
}

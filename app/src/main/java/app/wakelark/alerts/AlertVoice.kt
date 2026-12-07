package app.wakelark.alerts

import app.wakelark.service.Conversation
import android.content.Context
import app.wakelark.audio.CallState
import app.wakelark.audio.ConversationAudio
import app.wakelark.camera.CameraMode
import app.wakelark.service.ConversationGen
import app.wakelark.timers.AnnounceGate
import app.wakelark.util.AppLogger

/**
 * Server alerts by voice: read a fresh one aloud when the moment allows, hold it through a conversation or a call,
 * take a spoken answer to a question, and "any alerts". The voice service keeps the announce gate, the pending
 * question and the listening state, and lends them through [Host].
 */
class AlertVoice(private val context: Context, private val conv: Conversation, private val host: Host) {
    interface Host {
        val voiceModeEnabled: Boolean
        val convGen: ConversationGen
        fun announceWait(): AnnounceGate.Wait
        fun waitForCallEnd()
        fun onPrivateDevice(what: String): Boolean
        fun speakLocal(text: String, isPrivate: Boolean)
        fun startAnnouncement(line: String, opensMic: Boolean, isPrivate: Boolean, after: (() -> Unit)?)
        fun maybeAnnounce(): Boolean
        fun returnToWakeWordListening()
        fun sayLocal(line: String)
        fun beginResult(kind: String)
        fun userLine(text: String)
    }

    /** Alerts that arrived mid-conversation: read at the next pause, before the mic reopens. */
    val heldAlerts = mutableListOf<Alert>()

    /**
     * Alerts from the server (alerts/AlertCenter) have been posted as notifications that ring like a text and shown in
     * the chat (showAlertsInChat). A fresh one is also read aloud, like a call announcement: voice mode on, nothing else
     * going on, and a private device.
     * One-way: the mic does not open for a reply. A question is answered by voice, from its notification, the Alerts
     * screen, or by typing one of its options in the chat.
     * Returns true if it started reading.
     */
    fun onAlerts(batch: List<Alert>): Boolean {
        val nowS = System.currentTimeMillis() / 1000
        val line = Alerts.spokenLine(batch, nowS) ?: return false
        if (!host.voiceModeEnabled || CameraMode.isOpen) {
            AppLogger.i(TAG, "Alert shown, not read aloud: ${if (!host.voiceModeEnabled) "voice mode is off" else "camera mode is on"}")
            return false
        }
        val inCall = CallState.inCall(context)
        val held = if (inCall) "a call is on" else when (host.announceWait()) {
            AnnounceGate.Wait.NONE -> null
            AnnounceGate.Wait.SENTENCE -> "the user is mid-sentence"
            else -> "a conversation is on"
        }
        if (held != null) {
            heldAlerts.addAll(batch)
            AppLogger.i(TAG, "Alert held until the conversation pauses: $held")
            if (inCall) host.waitForCallEnd()
            return false
        }
        if (!host.onPrivateDevice("Alert shown")) return false
        val asked = Alerts.askedQuestion(batch, nowS)
        conv.pendingQuestion = asked
        if (conv.isVoiceActive) {
            // Between turns of a conversation: said now, then the conversation carries on.
            AppLogger.i(TAG, "Reading an alert aloud mid-conversation${if (asked != null) " (a question: the answer may be spoken)" else ""}")
            host.speakLocal(line, isPrivate = true)
            return true
        }
        ConversationAudio.acquire(context, why = "an alert")
        if (!ConversationAudio.holding) { AppLogger.i(TAG, "Alert shown, not read aloud: no headset or car connected"); return false }
        AppLogger.i(TAG, "Reading an alert aloud")
        // A question opens the mic for its answer, like an announced message; a plain alert is one-way.
        host.startAnnouncement(line, opensMic = asked != null, isPrivate = true,
            after = if (asked == null) ({ if (!host.maybeAnnounce()) host.returnToWakeWordListening() }) else null)
        return true
    }

    /** "Skip" after "Question from the server: ... Say Apply or Skip." Says what really happened: answered, already answered, expired or not sent. */
    fun runAnswerQuestion(text: String, q: Alert, index: Int) {
        val qid = q.qid ?: run { host.sayLocal("That question can't be answered by voice. Use the Alerts screen."); return }
        AppLogger.i(TAG, "Question $qid: answered by voice with option $index")
        host.beginResult("answer_question")
        host.userLine(text)
        var outcome = ""
        val say = host.convGen.guard { host.sayLocal(outcome) }
        AlertCenter.answer(context, qid, index) { line -> outcome = line; say() }
    }

    /** A held alert, if now is a pause. Stale ones (spokenLine keeps 15 minutes) stay on the Alerts screen. */
    fun maybeAnnounceAlerts(): Boolean {
        if (heldAlerts.isEmpty()) return false
        val batch = heldAlerts.toList()
        heldAlerts.clear()
        return onAlerts(batch)
    }

    fun runAskAlerts(text: String) {
        val kept = AlertCenter.kept(context)
        val line = Alerts.summary(kept, System.currentTimeMillis() / 1000, Alerts.isLatestAsk(text)) { AlertCenter.clock(context, it) }
        AppLogger.i(TAG, "Alerts asked for: ${kept.size} kept")
        host.beginResult("alerts")
        host.userLine(text)
        host.sayLocal(line)
    }

    private companion object {
        const val TAG = "VoiceService"
    }
}

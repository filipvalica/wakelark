package app.wakelark.service

import android.content.Context
import android.os.SystemClock
import app.wakelark.R
import app.wakelark.settings.SettingsManager
import app.wakelark.tts.AndroidTtsEngine
import app.wakelark.ui.VoiceSessionState
import app.wakelark.util.AppLogger

/**
 * A reply kept for later: the sentences not yet said when it was interrupted (a talk-over, a call,
 * the headset leaving), picked up again at the sentence it stopped on, or moved through with
 * "go back" and "skip ahead" ([ReplySeek]). The state lives in [Conversation]; the rules in
 * [ReplyHold] and [HeldReplyRules]. "Pause" stays with the conversation's endings in the voice service.
 */
class HeldReply(private val context: Context, private val conv: Conversation, private val host: Host) {

    /** Engines and settings are read on use: the service creates them in onCreate, after this helper may exist. */
    interface Host {
        val settings: SettingsManager
        val tts: AndroidTtsEngine
        val talkOverJudge: TalkOverJudge
        val foreground: ServiceForeground
        fun abortPendingSttStart()
        fun stopSttQuietly()
        fun startFollowUpListening()
        fun armBargeIn(talkOver: Boolean)
        fun userLine(text: String)
        fun sayLocal(line: String)
    }

    private val settingsManager get() = host.settings
    private val ttsEngine get() = host.tts
    private val talkOverJudge get() = host.talkOverJudge
    private val foreground get() = host.foreground

    fun replyFinishedInFollowUp(): Boolean = conv.replyLogDone && conv.inFollowUp && conv.replyLog.isNotEmpty()

    val hasHeldReply: Boolean
        get() {
            if ((conv.heldReply.isNotEmpty() || conv.replyHeld) && SystemClock.elapsedRealtime() - conv.heldAt > settingsManager.getHeldReplyMinutes() * 60_000L) dropHeldReply("stale")
            return conv.heldReply.isNotEmpty() || conv.replyHeld
        }

    /** Keep what the assistant had not said yet, and let the stream keep filling it. Call before stopping the voice. */
    fun holdReply() {
        val rest = ttsEngine.unspoken()
        val streaming = conv.streamingJob?.isActive == true
        if (rest.isEmpty() && !streaming) return
        conv.heldIntoMs = ttsEngine.playingForMs()
        conv.pausedByUser = false
        conv.heldReply.clear()
        conv.heldReply += rest
        conv.replyHeld = true
        conv.heldStreamDone = !streaming
        conv.heldAt = SystemClock.elapsedRealtime()
        AppLogger.i(TAG, "Reply held: ${rest.size} sentences left${if (streaming) ", stream still running" else ""}")
    }

    fun dropHeldReply(why: String) {
        talkOverJudge.clear()
        conv.pausedByUser = false
        if (conv.heldReply.isEmpty() && !conv.replyHeld) return
        AppLogger.i(TAG, "Held reply dropped ($why)")
        conv.heldReply.clear()
        if (!conv.heldStreamDone && conv.streamingJob?.isActive == true) conv.streamingJob?.cancel()
        conv.replyHeld = false
    }

    /** Pick the reply up at the sentence it stopped on. */
    fun resumeHeldReply() {
        talkOverJudge.clear()
        val rest = conv.heldReply.toList()
        conv.heldReply.clear()
        conv.replyHeld = false
        conv.pausedByUser = false
        // A wake phrase can cancel the stream while the reply is held; without this the resumed reply never marked its end.
        val streamEnded = HeldReplyRules.streamEnded(conv.heldStreamDone, conv.streamingJob?.isActive == true)
        AppLogger.i(TAG, "Resuming the reply: ${rest.size} sentences${if (streamEnded) "" else ", stream still running"}")
        conv.inFollowUp = false
        conv.inContinuation = false
        host.abortPendingSttStart()
        host.stopSttQuietly()
        if (rest.isEmpty() && streamEnded) { host.startFollowUpListening(); return }
        conv.turnInFlight = true
        conv.isVoiceActive = true
        host.armBargeIn(talkOver = true)
        VoiceSessionState.setSpeaking()
        foreground.update(app.wakelark.ui.AssistantNameUi.named(context, R.string.notification_speaking))
        for (sentence in rest) ttsEngine.speakQueued(sentence)
        if (streamEnded) ttsEngine.markStreamComplete()
    }

    /**
     * "Go back 30 seconds", "skip ahead", "go back to the start": rebuild the held rest from
     * the reply log at the new sentence and resume from there. A finished reply (follow-up
     * window still open) is held again from its log first, so "repeat that" after the end works.
     */
    fun seekReply(text: String, seek: ReplySeek) {
        val held = hasHeldReply
        val playing = if (held) (conv.replyLog.size - conv.heldReply.size).coerceAtLeast(0) else conv.replyLog.size
        val into = if (held) conv.heldIntoMs else 0L
        val target = ReplySeek.target(conv.replyLog, playing, into, seek, settingsManager.getTtsSpeechRate())
        // A skip past what has arrived while the stream still runs keeps the last known
        // sentence: with nothing queued, the stream's end-of-reply mark has no sentence to
        // finish on and the reply would never hand back to the follow-up listen.
        val to = if (held && !conv.heldStreamDone && conv.replyLog.isNotEmpty()) target.coerceAtMost(conv.replyLog.size - 1) else target
        AppLogger.i(TAG, "Reply seek $seek: sentence $playing (+${into}ms) -> $to of ${conv.replyLog.size}${if (held && !conv.heldStreamDone) ", stream still running" else ""}")
        host.userLine(text)
        if (!held) { conv.replyHeld = true; conv.heldStreamDone = true }
        conv.heldReply.clear()
        conv.heldReply += conv.replyLog.subList(to, conv.replyLog.size)
        conv.heldAt = SystemClock.elapsedRealtime()
        conv.heldIntoMs = 0L
        conv.replyLogDone = false
        if (conv.heldReply.isEmpty() && conv.heldStreamDone) {
            conv.replyHeld = false
            host.sayLocal(END_OF_REPLY)
            return
        }
        resumeHeldReply()
    }

    companion object {
        private const val TAG = "VoiceService"
        private const val END_OF_REPLY = "That was the end."
    }
}

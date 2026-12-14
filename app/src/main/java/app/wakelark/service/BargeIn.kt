package app.wakelark.service

import android.content.Context
import android.os.Handler
import app.wakelark.audio.CallState
import app.wakelark.audio.ConversationAudio
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger
import app.wakelark.wakeword.KwsWakeWordEngine
import app.wakelark.wakeword.WakeWordEngine

/**
 * The wake listener kept on while the assistant thinks or talks: the wake phrase over a request
 * that is out (BRG-1), and barge-in over a reply, with talk-over on earbuds or in the car. What a
 * barge-in does once it fires (hold the reply, judge the burst) is [TalkOver].
 */
class BargeIn(private val context: Context, private val conv: Conversation, private val host: Host) {

    /** Engines and settings are read on use: the service creates them in onCreate, after this helper may exist. */
    interface Host {
        val settings: SettingsManager
        val wakeWordEngine: WakeWordEngine
        val cueHandler: Handler
        val talkOverJudge: TalkOverJudge
        fun onWakeWordDetected()
        fun onBargeIn(source: String, confirm: Boolean)
        fun onStopKeyword()
        fun dropPendingTurn()
        fun startFollowUpListening()
    }

    private val settingsManager get() = host.settings
    private val wakeWordEngine get() = host.wakeWordEngine
    private val cueHandler get() = host.cueHandler
    private val talkOverJudge get() = host.talkOverJudge

    /** A request is out and no reply text has come back. */
    fun isThinking(): Boolean = conv.streamingJob?.isActive == true && !conv.replyChunkSeen

    /**
     * BRG-1: the wake phrase works while the assistant is thinking, not only while it talks. Armed when
     * the request goes out, with the same listener and conditions as barge-in over speech.
     */
    fun armWakeWhileThinking() {
        val kws = wakeWordEngine as? KwsWakeWordEngine
        if (!ThinkingListener.shouldArm(kws != null, settingsManager.isBargeIn(), CallState.inCall(context), conv.isVoiceActive) || conv.bargeInArmed) return
        armBargeIn(talkOver = false)
        conv.bargeInForThinking = conv.bargeInArmed
    }

    /** The wake phrase while a request is out: drop it, play the start tone and listen (BRG-1). */
    fun onWakeWhileThinking() {
        AppLogger.i(TAG, "Barge-in: wake phrase while the assistant is thinking, dropping the request and listening")
        disarmBargeIn()
        host.dropPendingTurn()
        conv.turnInFlight = false
        conv.questionMisses = 0
        conv.blankSpeechMisses = 0
        conv.pendingUtterance.setLength(0)
        conv.heardWordsThisUtterance = false
        conv.replyChunkSeen = false
        host.startFollowUpListening()
    }

    /**
     * While the assistant talks, keep the on-device wake listener running, with the echo-cancelling
     * mic source, instead of pausing it. Without this the mic was closed for the whole reply,
     * and a "yes" said over it was lost. Only the on-device
     * listener can do this: the Google one takes audio focus and would duck the reply.
     */
    fun armBargeIn(talkOver: Boolean = false) {
        val kws = wakeWordEngine as? KwsWakeWordEngine
        if (kws == null || !settingsManager.isBargeIn() || CallState.inCall(context)) {
            wakeWordEngine.pauseForTts()
            return
        }
        if (conv.bargeInArmed) {
            // Armed while the request was out (wake phrase only): the first spoken sentence adds talk-over.
            if (!(talkOver && conv.bargeInForThinking)) return
            disarmBargeIn()
        }
        conv.bargeInArmed = true
        // The recognizer has just been stopped; give it a moment to let go of the mic.
        cueHandler.postDelayed({
            if (!conv.bargeInArmed || kws.isListening) return@postDelayed
            // Echo cancelling only on the speaker: with earbuds or a car the voice is not in
            // the mic, and the wake model was tuned on unprocessed audio.
            // The rig's plain-mic experiment (test mode, plain-reply-mic-on): the speaker case on the plain mic.
            val plain = !ConversationAudio.holding && app.wakelark.testmode.TestMode.plainReplyMic
            kws.plainReplyArm = plain
            kws.audioSource = if (ConversationAudio.holding || plain) android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION
                else android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION
            // Talking over him: earbuds or a car only (on the speaker his own voice is too loud
            // in the mic for a level test), and only over real replies: over "Read it?" a quick
            // "yes" would stop the question and be lost before the recognizer opened.
            val mode = settingsManager.getInterruptMode()
            kws.pauseTalkOverInNoise = InterruptPolicy.pausesInNoise(mode)
            kws.onBurst = null
            kws.onKeyword = null
            if (talkOver && InterruptPolicy.talkOverArmed(mode) && ConversationAudio.holding) {
                kws.onSpeech = { if (conv.bargeInArmed) host.onBargeIn("talk-over (any speech, not the wake phrase)", confirm = true) }
                kws.onBurst = { end -> if (conv.bargeInArmed) talkOverJudge.onBurst(end) }
                // A "stop" the stream decodes before the level test calls a talk-over; without this it is ignored.
                kws.onKeyword = { kw -> if (conv.bargeInArmed && kw == TalkOverConfirm.STOP_TAG) host.onStopKeyword() }
            }
            kws.startListening(
                onWakeWordDetected = { host.onWakeWordDetected() },
                onError = { err ->
                    AppLogger.w(TAG, "Barge-in listener error: $err")
                    conv.bargeInArmed = false
                    conv.bargeInForThinking = false
                    kws.audioSource = android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION
                    kws.plainReplyArm = false
                },
            )
            AppLogger.i(TAG, "Barge-in armed (talk-over ${if (kws.onSpeech != null) "on" else "off"})")
        }, 250L)
    }

    /** Stops the barge-in listener before the recognizer or the idle wake listener takes the mic. */
    fun disarmBargeIn() {
        if (!conv.bargeInArmed) return
        conv.bargeInArmed = false
        conv.bargeInForThinking = false
        val kws = wakeWordEngine as? KwsWakeWordEngine ?: return
        try { kws.stop() } catch (_: Exception) { }
        kws.audioSource = android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION
        kws.plainReplyArm = false
    }

    companion object {
        private const val TAG = "VoiceService"
    }
}

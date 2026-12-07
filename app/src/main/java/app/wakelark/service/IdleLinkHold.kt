package app.wakelark.service

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.wakelark.audio.CallState
import app.wakelark.audio.ConversationAudio
import app.wakelark.util.AppLogger

/**
 * The Bluetooth voice link around a conversation: it lingers after one ends so the next wake does not
 * meet a headset still reconnecting, is held while idle when wake listens on the headset mic, and is
 * let go while music plays ([app.wakelark.audio.LinkHold] has the rules).
 */
class IdleLinkHold(private val context: Context, private val conv: Conversation, private val voiceModeOn: () -> Boolean) {

    private val voiceModeEnabled get() = voiceModeOn()

    /**
     * The conversation is over: the Bluetooth voice link stays for [app.wakelark.audio.LinkHold.LINGER_MS] so the next "Hey" does not meet
     * a headset still reconnecting, unless music is playing or a call is live.
     */
    fun releaseLinkAfterConversation() {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
        val ms = app.wakelark.audio.LinkHold.lingerMs(voiceModeEnabled, am?.isMusicActive == true, CallState.inCall(context), ConversationAudio.holding)
        ConversationAudio.releaseSoon(context, ms)
    }

    /**
     * Idle wake listens on the mic the device's calibration or override picks. When that is
     * the device's own mic, take the call link now and keep it while armed; ConversationAudio.acquire takes nothing
     * when the rule picks the phone mic or no headset is connected.
     */
    fun holdLinkForIdleWake() {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return
        if (!app.wakelark.audio.LinkHold.takeForIdle(voiceModeEnabled, am.isMusicActive, CallState.inCall(context), ConversationAudio.holding, conv.isVoiceActive, ConversationAudio.idleRefused)) return
        ConversationAudio.acquire(context, why = "idle wake")
        if (ConversationAudio.holding) ConversationAudio.releaseSoon(context, app.wakelark.audio.LinkHold.IDLE)
        watchPlaybackForIdleHold(am)
    }

    private var idlePlaybackCallback: android.media.AudioManager.AudioPlaybackCallback? = null

    /** Music started over an idle hold: let the link go so the music keeps full quality; take it back when it stops. */
    private fun watchPlaybackForIdleHold(am: android.media.AudioManager) {
        if (idlePlaybackCallback != null) return
        val cb = object : android.media.AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<android.media.AudioPlaybackConfiguration>?) {
                val music = am.isMusicActive
                if (app.wakelark.audio.LinkHold.dropIdle(ConversationAudio.lingering, music, CallState.inCall(context), voiceModeEnabled)) {
                    AppLogger.i(TAG, "Music started: releasing the Bluetooth voice link, wake listens on the phone mic while it plays")
                    ConversationAudio.release(context, why = "music started")
                } else if (!music && !conv.isVoiceActive && !ConversationAudio.holding) {
                    holdLinkForIdleWake()
                }
            }
        }
        try { am.registerAudioPlaybackCallback(cb, Handler(Looper.getMainLooper())); idlePlaybackCallback = cb } catch (e: Exception) { AppLogger.w(TAG, "playback watch failed: ${e.message}") }
    }

    /** The service is going: stop watching playback. */
    fun stop() {
        idlePlaybackCallback?.let { cb ->
            try { (context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager).unregisterAudioPlaybackCallback(cb) } catch (e: Exception) { AppLogger.w(TAG, "playback watch unregister failed: ${e.message}") }
        }
        idlePlaybackCallback = null
    }

    companion object {
        private const val TAG = "VoiceService"
    }
}

package app.wakelark.audio

import android.content.Context
import android.media.AudioManager

/**
 * Whether the phone is on a call (cellular, or a VoIP app such as WhatsApp or Meet).
 *
 * WHY: incoming texts and timers were read out over the top of a phone call, and taking
 * the headset for that (ConversationAudio) can pull the call's audio route away. While a
 * call is live the app stays silent and announces what waited once the call ends.
 *
 * Read from the audio mode, which needs no phone permission. The app sets
 * MODE_IN_COMMUNICATION itself while it holds the headset, so that mode only counts as
 * a call when the app is not the one holding it.
 */
object CallState {
    /** Modes that mean a call, as plain ints: CALL_REDIRECT and COMMUNICATION_REDIRECT are API 33+. */
    internal fun isCallMode(mode: Int, appHoldsHeadset: Boolean): Boolean = when (mode) {
        AudioManager.MODE_IN_CALL, AudioManager.MODE_RINGTONE, 4 /* CALL_SCREENING */, 5 /* CALL_REDIRECT */, 6 /* COMMUNICATION_REDIRECT */ -> true
        AudioManager.MODE_IN_COMMUNICATION -> !appHoldsHeadset
        else -> false
    }

    /** Set by the service's once-a-second look (VoipDetector): another app has a voice call going while the app holds the headset. */
    @Volatile var voipActive = false

    fun inCall(context: Context): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return isCallMode(am.mode, ConversationAudio.holding) || voipActive
    }
}

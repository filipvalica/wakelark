package app.wakelark.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaRecorder

/**
 * A call in another app (WhatsApp, Meet, Teams, a game's voice chat) treated like a phone call.
 *
 * WHY: [CallState] reads the audio mode, and the app sets MODE_IN_COMMUNICATION itself while it holds
 * the headset, so a VoIP call that starts then looks like the app's own mode and the app talked
 * over it. A call has a footprint the mode does not hide: another app records with the
 * VOICE_COMMUNICATION source and plays the far end with the VOICE_COMMUNICATION usage. Android gives
 * an app no uid for those sessions, so "another app" is worked out by subtraction: the sessions this app
 * knows it has open are taken off the counts, and what is left is someone else's.
 *
 * Needs no permission. One look can be a blip (an app opening and closing the mic), so [Watch]
 * wants two looks in a row to start and three quiet ones to stop.
 */
object VoipDetector {
    /** What the system shows right now. */
    data class Snapshot(val recordingVoiceComm: Int, val playingVoiceComm: Int)

    /** What this app has open itself. [playing]: its voice or a cue is sounding, so playback counts cannot tell whose they are. */
    data class Own(val recordingVoiceComm: Int, val playing: Boolean)

    fun foreignCall(s: Snapshot, own: Own): Boolean {
        val foreignRecording = s.recordingVoiceComm - own.recordingVoiceComm
        if (foreignRecording <= 0) return false
        return own.playing || s.playingVoiceComm > 0
    }

    /** Debounce: [START_LOOKS] positive looks in a row begin it, [STOP_LOOKS] negative ones end it. One look a second. */
    class Watch {
        var active = false
            private set
        private var run = 0

        fun look(positive: Boolean): Boolean {
            run = if (positive == active) 0 else run + 1
            if (!active && run >= START_LOOKS) { active = true; run = 0 }
            else if (active && run >= STOP_LOOKS) { active = false; run = 0 }
            return active
        }
    }

    const val START_LOOKS = 2
    const val STOP_LOOKS = 3

    /** Reads the system's active sessions. Null when it cannot be read (a call is then judged by the audio mode alone). */
    fun snapshot(context: Context): Snapshot? {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        return try {
            Snapshot(
                recordingVoiceComm = am.activeRecordingConfigurations.count { it.clientAudioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION },
                playingVoiceComm = am.activePlaybackConfigurations.count { it.audioAttributes.usage == AudioAttributes.USAGE_VOICE_COMMUNICATION },
            )
        } catch (_: Exception) { null }
    }
}

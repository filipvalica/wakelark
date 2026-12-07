package app.wakelark.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.SystemClock
import app.wakelark.R
import app.wakelark.util.AppLogger

/**
 * Plays one cue (a tone from res/raw or a spoken-cue file) at the cue volume and returns its
 * length in ms, 0 when nothing played, so the caller can wait it out. [soundsUntilMs] is when the
 * last cue ends plus 300 ms, for the "something is playing" checks. Log lines keep the
 * VoiceService tag and the "Cue trace" wording that the test rig reads.
 */
class CuePlayer(private val context: Context, private val cueVolume: () -> Float) {
    var soundsUntilMs = 0L
        private set

    /**
     * Maps a sound preference string (e.g. "ack_tone", "ack_chirp_01") to a raw resource ID.
     * The getters already resolve retired names (settings/CueSounds.kt); ack_tone stays as the
     * last-resort fallback so an unexpected name still makes a sound.
     */
    fun resolve(soundName: String): Int = CueRes.id(soundName).takeIf { it != 0 } ?: R.raw.ack_tone

    fun play(resId: Int, volume: Float = 1.0f, cueLabel: String = "cue", file: java.io.File? = null): Long {
        var mediaPlayer: MediaPlayer? = null
        try {
            val effectiveVolume = (volume * cueVolume()).coerceIn(0f, 1f)
            if (effectiveVolume <= 0f) {
                AppLogger.w(TAG, "Cue trace[$cueLabel] resId=$resId skipped — effective volume is $effectiveVolume")
                return 0L
            }
            val attrs = AudioAttributes.Builder()
                // USAGE_MEDIA, not SONIFICATION: sonification is muted when the ringer is on
                // silent/vibrate, which would silence every cue.
                .setUsage(if (ConversationAudio.holding) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            mediaPlayer = if (file != null) {
                MediaPlayer().also { mediaPlayer = it; it.setAudioAttributes(attrs); it.setDataSource(file.absolutePath); it.prepare() }
            } else {
                MediaPlayer.create(context, resId, attrs, 0)
            }
            val player = mediaPlayer
            if (player == null) {
                AppLogger.e(TAG, "Cue trace[$cueLabel] resId=$resId failed to load (MediaPlayer.create returned null)")
                return 0L
            }
            player.setVolume(effectiveVolume, effectiveVolume)
            player.setOnCompletionListener { done ->
                AppLogger.d(TAG, "Cue trace[$cueLabel] resId=$resId completed")
                done.release()
            }
            player.setOnErrorListener { failed, what, extra ->
                AppLogger.e(TAG, "Cue trace[$cueLabel] resId=$resId error: what=$what extra=$extra")
                failed.release()
                true
            }
            player.start()
            AppLogger.i(TAG, "Cue trace[$cueLabel] resId=$resId start vol=$effectiveVolume")
            soundsUntilMs = SystemClock.elapsedRealtime() + player.duration.toLong().coerceAtLeast(0L) + 300L
            return player.duration.toLong().coerceAtLeast(0L)
        } catch (e: Exception) {
            AppLogger.e(TAG, "Cue trace[$cueLabel] playback exception resId=$resId", e)
            try { mediaPlayer?.release() } catch (_: Exception) { }
            return 0L
        }
    }

    private companion object { const val TAG = "VoiceService" }
}

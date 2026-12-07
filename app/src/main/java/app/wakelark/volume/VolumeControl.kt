package app.wakelark.volume

import android.content.Context
import android.media.AudioManager
import app.wakelark.audio.CallState
import app.wakelark.audio.ConversationAudio
import app.wakelark.util.AppLogger

/**
 * Moves the volume for a [VolumeCommand] and returns the line to say. Stream choice is
 * [VolumeStreams]; the arithmetic is [VolumePlan]. Never goes past what was asked and clamps to
 * the stream's own range.
 *
 * Silence is applied after the report. The app's own speech plays on the media stream (and on the
 * call stream while it holds the earbuds), so a mute or a level of 0 would make its own report
 * inaudible: [Result.after] is run once the line has been spoken. Mute touches the media stream
 * only (so does unmute, and a muted media stream is what a volume question reports), and the call stream is never set below 1 notch, so the assistant stays audible with
 * earbuds. During a real call, mute is refused (the call screen does that).
 */
object VolumeControl {
    private const val TAG = "VolumeControl"

    /** [line] to say; [after], when not null, applies the change and must run once the line has been spoken. */
    class Result(val line: String, val after: (() -> Unit)? = null)

    fun run(context: Context, cmd: VolumeCommand): Result {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return Result("I couldn't reach the volume control.")
        val holding = ConversationAudio.holding
        val inRealCall = CallState.inCall(context) && !holding
        if (cmd == VolumeCommand.Mute && inRealCall) return Result(VolumePlan.MUTE_CALL_LINE)
        val streams = VolumeStreams.of(inRealCall, holding)
        val main = streams[0]
        val max = am.getStreamMaxVolume(main)
        val before = am.getStreamVolume(main)
        val levels = streams.associateWith { am.getStreamVolume(it) }
        val target = VolumePlan.target(cmd, before, max, VolumeStreams.floor(main))

        fun apply() {
            when (cmd) {
                VolumeCommand.Mute -> VolumeStreams.mutable(streams).forEach { am.adjustStreamVolume(it, AudioManager.ADJUST_MUTE, 0) }
                VolumeCommand.Unmute -> VolumeStreams.mutable(streams).forEach { am.adjustStreamVolume(it, AudioManager.ADJUST_UNMUTE, 0) }
                VolumeCommand.Query -> Unit
                else -> {
                    // A muted stream comes back on with the change; the main stream decides, the others follow its scale.
                    val scale = VolumePlan.scale10(target ?: before, max)
                    streams.forEach { s ->
                        val smax = am.getStreamMaxVolume(s)
                        val level = (if (s == main) target ?: before else VolumeStreams.levelFor(scale, smax)).coerceAtLeast(VolumeStreams.floor(s))
                        if (am.isStreamMute(s) && level > 0) am.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, 0)
                        am.setStreamVolume(s, level, 0)
                    }
                }
            }
            // Every stream touched, before and after (2026-11-13: the car showed no change and the log named one stream).
            val moved = streams.joinToString(", ") { "$it: ${levels[it]} -> ${am.getStreamVolume(it)} of ${am.getStreamMaxVolume(it)}${if (am.isStreamMute(it)) " muted" else ""}" }
            AppLogger.i(TAG, "volume $cmd, voice plays on stream ${ConversationAudio.playbackStream()}, reported stream $main; $moved")
        }

        if (VolumePlan.silences(cmd, target)) {
            val line = VolumePlan.line(cmd, before, target ?: 0, max, bluetooth = holding)
            AppLogger.i(TAG, "volume $cmd: report first, then silence")
            return Result(line) {
                try { apply() } catch (e: SecurityException) { AppLogger.w(TAG, "volume change refused: ${e.message}") }
            }
        }
        try {
            apply()
        } catch (e: SecurityException) {
            AppLogger.w(TAG, "volume change refused: ${e.message}")
            return Result("Android won't let me change the volume right now.")
        }
        val after = am.getStreamVolume(main)
        // Fixed-volume devices and some cars' absolute Bluetooth volume ignore the change: do not report it as the maximum or zero.
        if (target != null && after != target && after == before) {
            AppLogger.w(TAG, "volume $cmd ignored: stream $main stayed at $after, wanted $target")
            return Result("The phone didn't change the volume; it is still ${VolumePlan.scale10(after, max)}.")
        }
        return Result(VolumePlan.line(cmd, before, after, max, muted = VolumeStreams.anyMuted(streams) { am.isStreamMute(it) }, bluetooth = holding))
    }
}

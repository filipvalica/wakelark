package app.wakelark.media

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.view.KeyEvent
import app.wakelark.texts.MessageListener
import app.wakelark.util.AppLogger

/**
 * Sends a [MediaCommand] to whatever is playing (Audible, YouTube Music, podcasts).
 *
 * The active media sessions are readable because the app already holds notification
 * access for texts. Without that access it falls back to a media key event, which Android
 * routes to the app that played last; that covers play, pause and skip but not the
 * thirty-second jumps on every app.
 */
object MediaControl {
    private const val TAG = "MediaControl"
    private const val JUMP_MS = 30_000L

    /** Returns false when nothing could be sent (no player found). */
    fun send(context: Context, cmd: MediaCommand): Boolean {
        if (cmd == MediaCommand.STOP_LISTENING) return true
        val controller = pickController(context, cmd)
        if (controller != null) {
            val t = controller.transportControls
            when (cmd) {
                MediaCommand.PAUSE -> t.pause()
                MediaCommand.PLAY -> t.play()
                MediaCommand.NEXT -> t.skipToNext()
                MediaCommand.PREVIOUS -> t.skipToPrevious()
                MediaCommand.REWIND -> seekBy(controller, -JUMP_MS)
                MediaCommand.FORWARD -> seekBy(controller, JUMP_MS)
                MediaCommand.STOP_LISTENING -> error("returned at the top of send")
            }
            AppLogger.i(TAG, "$cmd sent to ${controller.packageName}")
            return true
        }
        val key = when (cmd) {
            MediaCommand.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaCommand.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaCommand.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaCommand.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            MediaCommand.REWIND -> KeyEvent.KEYCODE_MEDIA_REWIND
            MediaCommand.FORWARD -> KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
            MediaCommand.STOP_LISTENING -> error("returned at the top of send")
        }
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
        AppLogger.i(TAG, "$cmd sent as a media key (no session access)")
        return true
    }

    /** Prefer the player that is playing; for play, the most recent one. */
    private fun pickController(context: Context, cmd: MediaCommand): MediaController? {
        val sessions = try {
            val msm = context.getSystemService(MediaSessionManager::class.java) ?: return null
            msm.getActiveSessions(ComponentName(context, MessageListener::class.java))
        } catch (e: SecurityException) {
            AppLogger.i(TAG, "no notification access — falling back to media keys")
            return null
        } catch (e: Exception) {
            AppLogger.e(TAG, "media sessions unavailable", e)
            return null
        }.filter { it.packageName != context.packageName }
        if (sessions.isEmpty()) return null
        val playing = sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        return if (cmd == MediaCommand.PLAY) sessions.first() else playing ?: sessions.first()
    }

    private fun seekBy(c: MediaController, deltaMs: Long) {
        val ps = c.playbackState
        if (ps == null || ps.position == PlaybackState.PLAYBACK_POSITION_UNKNOWN) {
            if (deltaMs < 0) c.transportControls.rewind() else c.transportControls.fastForward()
            return
        }
        // The reported position is as of lastPositionUpdateTime; advance it if playing.
        val elapsed = if (ps.state == PlaybackState.STATE_PLAYING)
            ((SystemClock.elapsedRealtime() - ps.lastPositionUpdateTime) * ps.playbackSpeed).toLong() else 0L
        c.transportControls.seekTo((ps.position + elapsed + deltaMs).coerceAtLeast(0L))
    }
}

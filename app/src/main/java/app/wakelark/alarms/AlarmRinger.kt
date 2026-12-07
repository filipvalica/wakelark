package app.wakelark.alarms

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger

/**
 * Plays the alarm sound itself, looping until Stop or Snooze, instead of relying on a notification sound, which
 * Android can end early. It loops on the alarm stream with vibration until Stop or Snooze
 * (ringing screen, notification or voice) or the "Stop ringing after" setting, whichever comes first. The notification is silent.
 * Settings, Alarms: the sound (the phone's default, a picked alarm sound, or Silent) and whether it vibrates (default on).
 */
object AlarmRinger {
    private const val TAG = "AlarmRinger"

    private val main = Handler(Looper.getMainLooper())
    private val ringing = mutableSetOf<Int>()
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    /** The ringing screen closes itself when the ring ends some other way. */
    var onStopped: (() -> Unit)? = null
    private var appContext: Context? = null
    /** Settings, "Stop ringing after". */
    private var ringMinutes = 10
    // Unanswered: stop the sound and clear its ongoing notification, as a Stop would.
    private val timeout = Runnable {
        AppLogger.i(TAG, "alarm rang $ringMinutes min with no answer: stopping")
        appContext?.let { app.wakelark.timers.TimerManager.dismissAllDone(it) } ?: stopAll()
    }

    val isRinging get() = synchronized(this) { ringing.isNotEmpty() }

    fun start(context: Context, id: Int) {
        // Now, not on the next main-loop turn: the ringing screen checks [isRinging] as it opens and closed itself when it won the race.
        synchronized(this) { ringing += id }
        main.post { play(context, id) }
    }

    private fun play(context: Context, id: Int) {
        if (player != null) return
        val app = context.applicationContext
        appContext = app
        val settings = SettingsManager.getInstance(app)
        ringMinutes = settings.getAlarmRingMinutes()
        val chosen = settings.getAlarmSound()
        val vibrate = settings.isAlarmVibrate()
        if (chosen == "") {
            AppLogger.i(TAG, "alarm $id: sound is Silent in Settings")
        } else {
            // The sound picked in Settings, then the phone's alarm sound, then the default alarm and ringtone: a deleted file must not leave the alarm silent.
            val sounds = listOfNotNull(
                chosen?.let(android.net.Uri::parse),
                RingtoneManager.getActualDefaultRingtoneUri(app, RingtoneManager.TYPE_ALARM),
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
            ).distinct()
            playSound(app, sounds)
        }
        AppLogger.i(TAG, "alarm $id ringing until Stop or Snooze (looping on the alarm stream, vibrate ${if (vibrate) "on" else "off"})")
        if (vibrate) vibrator = (app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)?.also {
            try { it.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 600), 0)) } catch (_: Exception) { }
        }
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, ringMinutes * 60_000L)
    }

    /** Plays the first of [sounds] that works; a failure, at once or while preparing, moves on to the next. */
    private fun playSound(app: Context, sounds: List<android.net.Uri>) {
        val uri = sounds.firstOrNull() ?: run {
            AppLogger.e(TAG, "alarm sound failed on every fallback; the notification is the only signal")
            return
        }
        val p = MediaPlayer()
        try {
            p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            p.setDataSource(app, uri)
            p.isLooping = true
            // Prepared off the main thread: the full-screen intent is opening the ringing screen meanwhile.
            p.setOnPreparedListener { if (player === it) it.start() }
            p.setOnErrorListener { mp, what, extra ->
                AppLogger.w(TAG, "alarm sound error $what/$extra on $uri")
                if (player === mp) { player = null; mp.release(); playSound(app, sounds.drop(1)) }
                true
            }
            player = p
            p.prepareAsync()
        } catch (e: Exception) {
            AppLogger.w(TAG, "alarm sound $uri failed: ${e.javaClass.simpleName}")
            if (player === p) player = null
            p.release()
            playSound(app, sounds.drop(1))
        }
    }

    /** This alarm was stopped or snoozed; the sound ends when no alarm is left ringing. */
    fun stop(id: Int) = main.post {
        val left = synchronized(this) { ringing -= id; ringing.size }
        if (left == 0) silence()
    }

    fun stopAll() = main.post {
        synchronized(this) { ringing.clear() }
        silence()
    }

    private fun silence() {
        main.removeCallbacks(timeout)
        if (player == null && vibrator == null) return  // already silent (a Stop that also ran stopAll)
        // The sound may have failed to start: the vibration and the screen still end here.
        player?.let { p -> try { p.stop() } catch (_: Exception) { }; p.release() }
        player = null
        vibrator?.cancel()
        vibrator = null
        AppLogger.i(TAG, "alarm ring stopped")
        onStopped?.invoke()
    }
}

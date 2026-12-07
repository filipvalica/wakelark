package app.wakelark.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Audio files in the chat (v67, request 2026-11-17 11:00: "Isaac must be able to play an mp3 inside the chat"). The
 * assistant writes `[[audio: <path>]]` ([AudioTag]); the chat shows a player card, and a tap or "play the podcast"
 * ([app.wakelark.commands.ChatAudioCommand]) plays it. The file is downloaded from the server once (GET /v1/audio) and played from the phone,
 * so seeking needs nothing from the server.
 *
 * It plays as media (the car's music channel), and gives way to the conversation: the wake phrase takes audio focus, the
 * player pauses, and it carries on when the conversation lets go. A pause the user asked for is kept: only a pause the
 * focus caused resumes by itself.
 */
@android.annotation.SuppressLint("StaticFieldLeak")  // holds only the application context, which lives as long as the process
object ChatAudio {
    enum class Status { IDLE, DOWNLOADING, PLAYING, PAUSED, ERROR }

    data class State(val path: String? = null, val status: Status = Status.IDLE, val positionMs: Int = 0, val durationMs: Int = 0,
                     val downloadedPct: Int = 0, val error: String? = null) {
        /** Audio focus refused (a call holds the audio): stay paused and say why on the card, so the tap is not silent. */
        fun focusRefused() = copy(status = Status.PAUSED, error = "Audio is busy right now.")

        fun playing() = copy(status = Status.PLAYING, error = null)

        /** The card's time line: the clock, or what went wrong. */
        fun cardLine(tapToPlay: String, downloading: String): String = when {
            status == Status.DOWNLOADING -> downloading
            status == Status.ERROR -> error ?: ""
            status == Status.PAUSED && error != null -> error
            durationMs > 0 -> "${AudioTag.clock(positionMs)} / ${AudioTag.clock(durationMs)}"
            else -> tapToPlay
        }
    }

    private const val TAG = "ChatAudio"
    private const val KEEP_FILES = 3
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var pausedByFocus = false
    private var appCtx: Context? = null

    /** A file is loaded (playing or paused), so "pause", "resume", "back 30 seconds" mean this player. */
    val loaded get() = player != null

    val playing get() = _state.value.status == Status.PLAYING

    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            try { _state.value = _state.value.copy(positionMs = p.currentPosition) } catch (_: IllegalStateException) { return }
            if (_state.value.status == Status.PLAYING) main.postDelayed(this, 500L)
        }
    }

    /** The card's button: plays [path], or pauses and resumes it when it is the one loaded. */
    fun toggle(c: Context, path: String) {
        val s = _state.value
        when {
            s.path == path && s.status == Status.PLAYING -> pause(byUser = true)
            s.path == path && s.status == Status.PAUSED -> resume(c)
            s.path == path && s.status == Status.DOWNLOADING -> Unit
            else -> play(c, path)
        }
    }

    fun play(c: Context, path: String) {
        appCtx = c.applicationContext
        stop()
        _state.value = State(path, Status.DOWNLOADING)
        val ctx = c.applicationContext
        Thread({
            val file = try { fetch(ctx, path) } catch (e: Exception) {
                AppLogger.w(TAG, "download failed: ${e.javaClass.simpleName} ${e.message?.take(80)}")
                main.post { if (_state.value.path == path) _state.value = State(path, Status.ERROR, error = "Couldn't get the file from the server.") }
                return@Thread
            }
            main.post { if (_state.value.path == path) start(ctx, path, file) }
        }, "chat-audio").start()
    }

    private fun fetch(c: Context, path: String): File {
        val dir = File(c.cacheDir, "chat-audio").apply { mkdirs() }
        val ext = path.substringAfterLast('.', "mp3").lowercase().take(4)
        val name = MessageDigest.getInstance("SHA-1").digest(path.toByteArray()).joinToString("") { "%02x".format(it) }
        val out = File(dir, "$name.$ext")
        if (out.isFile && out.length() > 0) return out
        val req = app.wakelark.alerts.AlertCenter.builder(SettingsManager.getInstance(c), "/v1/audio?path=${URLEncoder.encode(path, "UTF-8")}").build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            val body = r.body ?: throw java.io.IOException("empty")
            val total = body.contentLength()
            val tmp = File(dir, "$name.part")
            tmp.outputStream().use { o ->
                body.byteStream().use { i ->
                    val buf = ByteArray(64 * 1024)
                    var got = 0L
                    var lastPct = -1
                    while (true) {
                        val n = i.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        got += n
                        val pct = if (total > 0) (got * 100 / total).toInt() else 0
                        if (pct / 5 != lastPct / 5) { lastPct = pct; main.post { if (_state.value.path == path) _state.value = _state.value.copy(downloadedPct = pct) } }
                    }
                }
            }
            if (!tmp.renameTo(out)) throw java.io.IOException("cache write")
        }
        // A podcast is tens of MB: keep the newest few, not every file ever played.
        dir.listFiles()?.filter { it.isFile && it != out }?.sortedByDescending { it.lastModified() }?.drop(KEEP_FILES - 1)?.forEach { it.delete() }
        AppLogger.i(TAG, "downloaded ${out.length() / 1024} KB")
        return out
    }

    private fun start(c: Context, path: String, file: File) {
        val p = MediaPlayer()
        try {
            p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            p.setWakeMode(c, PowerManager.PARTIAL_WAKE_LOCK)
            p.setDataSource(file.absolutePath)
            p.prepare()
        } catch (e: Exception) {
            AppLogger.w(TAG, "could not open the file: ${e.javaClass.simpleName}")
            p.release()
            _state.value = State(path, Status.ERROR, error = "The file couldn't be played.")
            return
        }
        p.setOnCompletionListener { AppLogger.i(TAG, "finished"); stop(); _state.value = State(path, Status.IDLE) }
        p.setOnErrorListener { _, what, extra ->
            AppLogger.w(TAG, "playback error $what/$extra")
            stop()
            _state.value = State(path, Status.ERROR, error = "Playback failed.")
            true
        }
        player = p
        _state.value = State(path, Status.PAUSED, 0, p.duration, 100)
        resume(c)
    }

    fun resume(c: Context) {
        val p = player ?: return
        pausedByFocus = false
        if (!takeFocus(c)) { AppLogger.i(TAG, "no audio focus: stays paused"); _state.value = _state.value.focusRefused(); return }
        p.start()
        _state.value = _state.value.playing()
        main.removeCallbacks(tick); main.post(tick)
        AppLogger.i(TAG, "playing at ${p.currentPosition / 1000}s of ${p.duration / 1000}s")
    }

    /** [byUser]: "pause" or the button; such a pause is kept when the conversation lets go of the audio. */
    fun pause(byUser: Boolean) {
        val p = player ?: return
        if (_state.value.status != Status.PLAYING) { if (byUser) pausedByFocus = false; return }
        try { p.pause() } catch (_: IllegalStateException) { }
        pausedByFocus = !byUser
        _state.value = _state.value.copy(status = Status.PAUSED, positionMs = p.currentPosition)
        if (byUser) dropFocus()
        AppLogger.i(TAG, "paused ${if (byUser) "by the user" else "for the conversation"} at ${p.currentPosition / 1000}s")
    }

    fun seekBy(ms: Int) {
        val p = player ?: return
        val to = (p.currentPosition + ms).coerceIn(0, p.duration)
        p.seekTo(to)
        _state.value = _state.value.copy(positionMs = to)
    }

    fun seekTo(ms: Int) {
        val p = player ?: return
        p.seekTo(ms.coerceIn(0, p.duration))
        _state.value = _state.value.copy(positionMs = ms)
    }

    fun stop() {
        main.removeCallbacks(tick)
        player?.let { try { it.stop() } catch (_: IllegalStateException) { }; it.release() }
        player = null
        pausedByFocus = false
        dropFocus()
        if (_state.value.status != Status.ERROR) _state.value = _state.value.copy(status = Status.IDLE)
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> pause(byUser = false)
            // Permanent: Android never sends a gain after this, so do not promise an auto-resume.
            AudioManager.AUDIOFOCUS_LOSS -> { pause(byUser = false); pausedByFocus = false; dropFocus() }
            AudioManager.AUDIOFOCUS_GAIN -> if (pausedByFocus) appCtx?.let { resume(it) }
        }
    }

    private fun takeFocus(c: Context): Boolean {
        val am = c.getSystemService(AudioManager::class.java) ?: return true
        val req = focus ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(focusListener, main)
            .build().also { focus = it }
        return am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun dropFocus() {
        val req = focus ?: return
        appCtx?.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(req)
        focus = null
    }
}



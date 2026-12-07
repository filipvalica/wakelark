package app.wakelark.camera

import android.graphics.Bitmap
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Shared state between the camera screen ([CameraActivity], which owns the camera and draws)
 * and the voice service (which hears the user, sends frames and speaks the answers). The voice
 * pipeline is unchanged by camera mode; while it is on, what the user says goes to the look call
 * with a frame instead of to the assistant (docs: CAPABILITIES.md, "Camera mode").
 */
object CameraMode {
    enum class Status { IDLE, SENT, THINKING }

    /** What the camera screen can hand the service. Set while the screen is open. */
    interface FrameSource {
        /** The sharpest upright preview frame from just before [endOfSpeechMs] (elapsedRealtime). */
        fun frame(endOfSpeechMs: Long): Bitmap?
        /** A full-resolution upright still, for a close look; [done] runs once, null on failure. */
        fun still(done: (Bitmap?) -> Unit)
        /** "Take a photo" while the screen holds the camera: saved to the gallery like a voice photo. */
        fun savePhoto(done: (Uri?) -> Unit)
        /**
         * Before a frame is sent for a look: focus and metering at the centre (or the tapped point),
         * settled for about 600 ms at most, and frames older than the last zoom or focus change are
         * dropped. [done] runs on the main thread.
         */
        fun settle(done: () -> Unit) { done() }
        /** The zoom range, null while the camera is not ready. */
        fun zoomInfo(): ZoomInfo? = null
        /** "Zoom in" and its kin ([CameraModeCommand.ZOOM_IN] ...); [done] gets null when the camera is not ready. */
        fun zoom(cmd: CameraModeCommand, done: (ZoomChange?) -> Unit) { done(null) }
        /** Zoom to [ratio], focus, one full-resolution still, then back to the zoom it had. Null on failure. */
        fun zoomShoot(ratio: Float, done: (RawStill?) -> Unit) { done(null) }
        /**
         * A burst look: for up to the config's window, the sharp, distinct upright frames the camera sees
         * while the user pans (BurstPicker), at most its cap. [done] gets them in order taken; empty or null
         * when the camera has none (the caller then takes [frame]).
         */
        fun burst(config: BurstPicker.Config, done: (List<Bitmap>?) -> Unit) { done(null) }
    }

    class ZoomChange(val before: Float, val after: Float, val max: Float)

    /**
     * The answer on screen: the exact frame it is about, frozen, with the drawing. A burst look also
     * holds all its pictures in [frames] (counted from 1 by the boxes); [frame] is the one shown first.
     */
    class Shown(val frame: Bitmap, val answer: LookAnswer, val frames: List<Bitmap> = emptyList())

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active
    val isActive get() = _active.value
    /** The camera screen exists and was not asked to close, also while it is stopped ([paused]). */
    val isOpen get() = frames != null && _wanted.value

    private val _status = MutableStateFlow(Status.IDLE)
    val status: StateFlow<Status> = _status

    private val _shown = MutableStateFlow<Shown?>(null)
    val shown: StateFlow<Shown?> = _shown

    /** Set false by the service ("stop camera"); the screen closes itself, also while stopped. */
    private val _wanted = MutableStateFlow(true)
    val wanted: StateFlow<Boolean> = _wanted

    private val _watching = MutableStateFlow(false)
    /** Watch mode: the screen sends a frame when the scene changes; set by "watch me work", cleared by "stop watching" or on close. */
    val watching: StateFlow<Boolean> = _watching
    val isWatching get() = _watching.value
    @Volatile var watchQuiet = false
        private set
    fun setWatching(on: Boolean, quiet: Boolean = false) {
        _watching.value = on
        watchQuiet = on && quiet
    }

    private val _thermal = MutableStateFlow(WatchPolicy.Thermal.NORMAL)
    /** The phone's heat as the screen reads it every 10 s; the service speaks once when watching pauses. */
    val thermal: StateFlow<WatchPolicy.Thermal> = _thermal
    fun setThermal(t: WatchPolicy.Thermal) { _thermal.value = t }

    /** A gated frame from the screen: upright, 1024 x 768 at most, with how far the scene moved (0-255). True when the service took it. */
    @Volatile var onWatchFrame: ((Bitmap, Double) -> Boolean)? = null
    /** elapsedRealtime of the last frame sent for any reason; the screen's gate counts a spoken-question frame as "the last frame sent". */
    @Volatile var lastFrameSentMs = 0L
    @Volatile var stats: WatchStats? = null
    /** Counters for the whole camera session, watching or not; set by the screen, logged every 10 minutes and on close. */
    @Volatile var session: SessionStats? = null

    @Volatile var frames: FrameSource? = null
    /** Last speech or look, elapsedRealtime; the screen closes after 5 minutes without either. */
    @Volatile var lastActivityMs = 0L
    @Volatile var framesSent = 0
    /** Set by the screen's "Look" button; the service sends a frame as if "look" had been said. */
    @Volatile var onLookTapped: (() -> Unit)? = null

    fun opened(source: FrameSource, nowMs: Long) {
        frames = source
        lastActivityMs = nowMs
        framesSent = 0
        _wanted.value = true
        _shown.value = null
        _status.value = Status.IDLE
        _thermal.value = WatchPolicy.Thermal.NORMAL
        lastFrameSentMs = 0L
        _active.value = true
    }

    /** Only the screen that opened camera mode closes it (a second launch must not be closed by the first's teardown). */
    fun closed(source: FrameSource) {
        if (frames !== source) return
        _active.value = false
        _watching.value = false
        watchQuiet = false
        frames = null
        _shown.value = null
        _status.value = Status.IDLE
    }

    /**
     * "Stop camera". Camera mode ends here, not when the screen finishes: with the phone locked
     * or another app in front the screen is stopped, its close runs late, and until then every
     * sentence went to the look call with an old frame.
     */
    fun requestClose() {
        _wanted.value = false
        _active.value = false
        _watching.value = false
        watchQuiet = false
        _shown.value = null
        _status.value = Status.IDLE
    }

    /**
     * The screen went to the background (phone locked, another app in front). The camera is
     * unbound then, so the frames on hand are old: camera mode counts as off, and speech goes to
     * the assistant as usual, until the screen is back ([resumed]).
     */
    fun paused(source: FrameSource) {
        if (frames !== source) return
        _active.value = false
        _shown.value = null
        _status.value = Status.IDLE
    }

    fun resumed(source: FrameSource) {
        if (frames !== source || !_wanted.value) return
        _active.value = true
    }
    fun setStatus(s: Status) { _status.value = s }
    fun show(s: Shown) { _shown.value = s }
    fun goLive() { _shown.value = null }
}

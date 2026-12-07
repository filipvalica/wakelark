package app.wakelark.camera

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Size
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.MeteringPoint
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.camera.view.transform.CoordinateTransform
import androidx.camera.view.transform.ImageProxyTransformFactory
import androidx.camera.view.transform.OutputTransform
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.wakelark.R
import app.wakelark.settings.SettingsManager
import app.wakelark.ui.AssistantNameUi
import app.wakelark.util.AppLogger
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * Camera mode's screen: the back camera full screen while
 * the user talks to the assistant as usual. It owns the camera and draws; the voice service hears the
 * user, asks [CameraMode.FrameSource] for a frame and sends it. When an answer comes back
 * the preview is replaced by the exact frame it was about, with the boxes, for 10 s or until
 * tapped or "back": the camera moves between capture and answer, and a frozen frame is always
 * right. Leaves on "stop camera", the back button, the close button, or 5 minutes without speech.
 */
class CameraActivity : AppCompatActivity() {
    private val navDrawer by lazy { app.wakelark.ui.NavDrawer(this, R.id.nav_camera) }

    companion object {
        private const val TAG = "CameraMode"
        /** While boxes are being followed the grid is read faster than the sharpness gate (WatchPolicy.analysisIntervalMs): 10 a second keeps a box on a moving item. */
        private const val TRACK_EVERY_MS = 100L
        /** A box that cannot be found in the live view within this long stays on the frozen frame. */
        private const val ACQUIRE_MS = 2_500L
        /** The gate and the tracker work on grids this wide (WatchGate wants about 64 x 48). */
        private const val GRID_W = 160
        private const val GATE_W = 64
        private const val GATE_H = 48
        private const val FREEZE_MS = 10_000L
        private const val TICK_MS = 10_000L
        private const val STATS_EVERY_MS = 60_000L
        private const val SESSION_EVERY_MS = 10 * 60_000L
        /** A close look decodes the full photo at half size: about 3 MP, still far more detail than the 512 px close-up needs. */
        private const val STILL_SAMPLE = 2
    }

    private lateinit var preview: PreviewView
    private lateinit var frozen: ImageView
    private lateinit var overlay: LookOverlayView
    private lateinit var banner: TextView
    private lateinit var caption: TextView
    private lateinit var badge: TextView
    private lateinit var watchCounter: TextView
    private lateinit var dot: View
    private var controller: LifecycleCameraController? = null
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val stillExecutor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    /** Captures asked for and not answered yet; onDestroy answers them with null (PendingCaptures). */
    private val pendingStills = PendingCaptures<Bitmap>()
    private val pendingPhotos = PendingCaptures<Uri>()
    private val pendingZoomShots = PendingCaptures<RawStill>()
    private val pendingZooms = PendingCaptures<CameraMode.ZoomChange>()
    private val pendingBursts = PendingCaptures<List<Bitmap>>()
    /** A burst look in progress: the analysis stream offers its frames here. */
    @Volatile private var burstPicker: BurstPicker<Pair<Bitmap, Int>>? = null
    /** Which picture of a burst answer is on screen, counted from 1. */
    private var shownFrame = 1
    /** Analysis frames, downscaled to the send size but not yet rotated, with their rotation. */
    private val recent = FrameSelector<Pair<Bitmap, Int>>()
    @Volatile private var lastAnalyzedMs = 0L
    @Volatile private var lastTrackedMs = 0L
    private val settings by lazy { SettingsManager.getInstance(this) }

    // Zoom and focus (lane Z): pinch and tap on the preview, focus before a look, frames from before a change dropped
    private val shooter by lazy { ZoomShooter({ controller?.cameraControl }, { controller?.cameraInfo }, main, ContextCompat.getMainExecutor(this)) }
    /** Frames older than this (a zoom or a focus change) are never sent. */
    @Volatile private var changeMs = 0L
    /** The last tapped focus point, kept for the looks that follow until the zoom changes. */
    private var tapped: MeteringPoint? = null
    private var loggedAnalysisSize = false

    // Watch mode
    private val gate = WatchGate()
    @Volatile private var level = WatchPolicy.Thermal.NORMAL
    private var seenFrameSentMs = 0L
    private var lastStatsLogMs = 0L

    // Live boxes: the tracker and the answer it follows
    private val tracker = BoxTracker()
    /** Phase 4: the movement of the whole view, for the boxes the patch tracker cannot hold (shelves, look-alikes, many items). */
    private val scene = SceneTracker()
    @Volatile private var trackerOn = false
    @Volatile private var trackedShown: CameraMode.Shown? = null
    @Volatile private var trackStartedMs = 0L
    /** Size of the upright analysis grid, 0 until the first frame; the tracker's reference must match it. */
    @Volatile private var upGridW = 0
    @Volatile private var upGridH = 0
    /** The larger grid the scene tracker works on (it needs more texture than the 160-wide grid keeps). */
    @Volatile private var trackGridW = 0
    @Volatile private var trackGridH = 0
    private var everLocated = false
    private var sceneCounted = false
    private var reacquiredSeen = 0
    private var liveFollow = false
    /** Between onStart and onStop. A frame analyzed after onStop is not kept: it would be stale by the next start. */
    @Volatile private var visible = false
    private var lastThermal = -1
    private var lastThermalLogMs = 0L
    private var batteryAtOpen = -1
    private var lastSessionLogMs = 0L

    private var leaveReason: String? = null

    /** Every self-initiated exit goes through here so the log names why camera mode closed. */
    private fun leave(reason: String) {
        leaveReason = reason
        AppLogger.i(TAG, "leaving camera mode: $reason")
        finish()
    }

    private val unfreeze = Runnable { CameraMode.goLive() }

    private val askPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startCamera() else {
            Toast.makeText(this, R.string.camera_no_permission, Toast.LENGTH_LONG).show()
            leave("camera permission denied")
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val idle = SystemClock.elapsedRealtime() - CameraMode.lastActivityMs
            if (WatchPolicy.shouldCloseIdle(idle, CameraMode.isWatching)) {
                leave("no speech for ${idle / 1000}s")
                return
            }
            val headroom = readHeadroom()
            checkThermal(headroom)
            logThermal(force = false, headroom)
            updateWatchCounter()
            logWatchStats(force = false)
            logSession(force = false)
            main.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_camera)
        preview = findViewById(R.id.previewView)
        frozen = findViewById(R.id.frozenView)
        overlay = findViewById(R.id.lookOverlay)
        banner = findViewById(R.id.lookBanner)
        caption = findViewById(R.id.lookCaption)
        badge = findViewById(R.id.frozenBadge)
        watchCounter = findViewById(R.id.watchCounter)
        dot = findViewById(R.id.statusDot)
        dot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.GRAY); setStroke(2, Color.WHITE) }

        findViewById<ImageButton>(R.id.btnCameraMenu).setOnClickListener { navDrawer.open() }
        findViewById<View>(R.id.btnCameraLook).setOnClickListener { CameraMode.onLookTapped?.invoke() }
        frozen.setOnClickListener { onFrozenTap() }
        installGestures()
        // The frozen frame's matrix changes when the phone turns (tripod in landscape): redraw on it.
        frozen.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyOverlay() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (CameraMode.shown.value != null) CameraMode.goLive() else leave("back pressed")
            }
        })
        // After camera mode's own Back, so Back with the drawer open closes the drawer first (the last callback added wins).
        navDrawer.install()

        CameraMode.opened(source, SystemClock.elapsedRealtime())
        batteryAtOpen = battery()
        CameraMode.session = SessionStats(SystemClock.elapsedRealtime(), batteryAtOpen)
        lastSessionLogMs = SystemClock.elapsedRealtime()
        AppLogger.i(TAG, "camera mode on (battery $batteryAtOpen%)")
        logThermal(force = true)
        main.postDelayed(tick, TICK_MS)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { CameraMode.shown.collect { showAnswer(it) } }
                launch { CameraMode.status.collect { showStatus(it) } }
                launch { CameraMode.watching.collect { watchChanged(it) } }
            }
        }
        // Outside repeatOnLifecycle: "stop camera" with the phone locked must still close the
        // screen, not wait until it is next on screen.
        lifecycleScope.launch { CameraMode.wanted.collect { if (!it) leave("camera off was asked for") } }

        if (VoicePhoto.hasPermission(this)) startCamera() else askPermission.launch(Manifest.permission.CAMERA)
    }

    private fun startCamera() {
        val c = LifecycleCameraController(this).apply {
            cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
            setEnabledUseCases(CameraController.IMAGE_CAPTURE or CameraController.IMAGE_ANALYSIS)
            imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
            // One analysis frame serves both the sharpness check and the upload (research §5).
            // The logs showed 768x768 frames from this target (spec: 1024x768); the first frame's real size is logged. setImageAnalysisResolutionSelector needs camera-view 1.4.
            imageAnalysisTargetSize = CameraController.OutputSize(Size(1280, 960))
            // Pinch and tap are handled by installGestures: PreviewView's own tap focus cancels after 5 s.
            isPinchToZoomEnabled = false
            isTapToFocusEnabled = false
            imageCaptureTargetSize = CameraController.OutputSize(AspectRatio.RATIO_4_3)
            imageCaptureMode = ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
            setImageAnalysisAnalyzer(analysisExecutor) { analyze(it) }
        }
        try {
            c.bindToLifecycle(this)
            preview.controller = c
            controller = c
        } catch (e: Exception) {
            AppLogger.e(TAG, "camera unavailable", e)
            Toast.makeText(this, e.message ?: "Camera unavailable", Toast.LENGTH_LONG).show()
            leave("camera unavailable")
        }
    }

    private fun analyze(proxy: ImageProxy) {
        try {
            val now = SystemClock.elapsedRealtime()
            if (!visible) return
            val bitmapDue = now - lastAnalyzedMs >= WatchPolicy.analysisIntervalMs(level)
            val trackDue = trackerOn && now - lastTrackedMs >= TRACK_EVERY_MS
            if (!bitmapDue && !trackDue) return
            val grid = lumaOf(proxy)
            val rot = proxy.imageInfo.rotationDegrees
            if (!loggedAnalysisSize) { loggedAnalysisSize = true; AppLogger.i(TAG, "analysis stream ${proxy.width}x${proxy.height} rot $rot") }
            val up = grid.rotate(rot)
            upGridW = up.w
            upGridH = up.h
            if (trackDue) {
                lastTrackedMs = now
                val big = lumaOf(proxy, SceneTracker.TRACK_W).rotate(rot)
                trackGridW = big.w
                trackGridH = big.h
                trackStep(up, big, proxy, rot)
            }
            if (!bitmapDue) return
            lastAnalyzedMs = now
            val score = grid.sharpness()
            val full = proxy.toBitmap()
            val size = LookFrames.main(full.width, full.height)
            val small = if (size.w == full.width && size.h == full.height) full
                else Bitmap.createScaledBitmap(full, size.w, size.h, true).also { full.recycle() }
            recent.offer(now, score, small to rot)
            if (now >= changeMs) burstPicker?.offer(now, score, grid.shrink(GATE_W, GATE_H), small to rot)
            watchStep(now, grid, score, small, rot)
        } catch (e: Exception) {
            AppLogger.w(TAG, "analysis frame failed: ${e.message}")
        } finally {
            proxy.close()
        }
    }

    /** A luma grid [gridW] cells wide (default GRID_W) taken straight from the Y plane, in sensor orientation. */
    private fun lumaOf(proxy: ImageProxy, gridW: Int = GRID_W): LumaGrid {
        val plane = proxy.planes[0]
        val buf = plane.buffer
        return LumaGrid.fromPlane(proxy.width, proxy.height, plane.rowStride, plane.pixelStride, buf.limit(), gridW) { buf.get(it).toInt() and 0xff }
    }

    /**
     * Watch mode: offers the tiny grid to the gate; when it fires, the service gets
     * the frame and decides whether it can take it now (it is busy while the user talks or the
     * assistant answers). A frame the user's own question sent counts as the last one sent.
     */
    private fun watchStep(now: Long, grid: LumaGrid, sharpness: Double, small: Bitmap, rot: Int) {
        if (!CameraMode.isWatching || !CameraMode.isActive) return
        if (!WatchRemarks.sendsFrames(settings.getWatchRemarks(), CameraMode.watchQuiet)) return
        val interval = WatchPolicy.gateIntervalMs(settings.getWatchIntervalSec(), level) ?: return
        val sent = CameraMode.lastFrameSentMs
        val gridSmall = grid.shrink(GATE_W, GATE_H)
        if (!gate.offer(now, gridSmall, sharpness, interval)) {
            if (sent > seenFrameSentMs) { seenFrameSentMs = sent; gate.sent(now) }
            return
        }
        if (sent > seenFrameSentMs) { seenFrameSentMs = sent; gate.sent(now); return }
        val taken = CameraMode.onWatchFrame?.invoke(upright(small, rot), gate.lastChange) == true
        if (taken) {
            gate.sent(now); seenFrameSentMs = CameraMode.lastFrameSentMs
            main.post { updateWatchCounter() }
        } else gate.snooze(now, 2_000L)
    }

    /** Spec §3.9: a watch session shows how many frames it has sent. */
    private fun updateWatchCounter() {
        val on = CameraMode.isWatching
        watchCounter.visibility = if (on) View.VISIBLE else View.GONE
        if (on) (CameraMode.stats?.gated ?: 0).let { n -> watchCounter.text = resources.getQuantityString(R.plurals.camera_watch_counter, n, n) }
    }

    private fun watchChanged(on: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (on) {
            gate.reset()
            seenFrameSentMs = CameraMode.lastFrameSentMs
            CameraMode.stats = WatchStats(now, battery())
            lastStatsLogMs = now
            main.post { updateWatchCounter() }
            AppLogger.i(TAG, "watch mode on: every ${settings.getWatchIntervalSec()}s at most, ${if (CameraMode.watchQuiet) "quiet" else "normal"}")
        } else if (CameraMode.stats != null) {
            logWatchStats(force = true)
            AppLogger.i(TAG, "watch mode off")
            CameraMode.stats = null
            main.post { updateWatchCounter() }
        }
    }

    /** Spec §3.8: one summary line every 10 minutes and when the screen closes (frames, kept stills, cost, thermal peak, battery drop). */
    private fun logSession(force: Boolean) {
        val st = CameraMode.session ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastSessionLogMs < SESSION_EVERY_MS) return
        lastSessionLogMs = now
        AppLogger.i(TAG, st.line(now, battery(), CameraMode.framesSent))
    }

    private fun logWatchStats(force: Boolean) {
        val st = CameraMode.stats ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastStatsLogMs < STATS_EVERY_MS) return
        lastStatsLogMs = now
        AppLogger.i(TAG, st.line(now, battery()))
    }

    /** Spec §3.8: every 10 s the phone's heat sets how fast the stream is read and whether watching pauses. */
    private fun checkThermal(headroom: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val next = WatchPolicy.thermal(headroom, pm.currentThermalStatus, level)
        if (next == level) return
        AppLogger.i(TAG, "thermal level $level -> $next (headroom ${"%.2f".format(headroom)})")
        level = next
        CameraMode.setThermal(next)
        preview.alpha = if (next == WatchPolicy.Thermal.PAUSED) 0.35f else 1f
    }

    // ── live boxes ─────────────────────────────────────

    /** Runs on the analysis thread: follows the boxes into this frame and hands the result to the screen. */
    private fun trackStep(up: LumaGrid, big: LumaGrid, proxy: ImageProxy, rot: Int) {
        val shown = trackedShown ?: return
        val res = tracker.update(up)
        val move = scene.update(big)
        val sceneLost = scene.lost
        val reacquired = scene.reacquired - reacquiredSeen
        reacquiredSeen = scene.reacquired
        val src = try {
            ImageProxyTransformFactory().apply { isUsingRotationDegrees = true }.getOutputTransform(proxy)
        } catch (e: Exception) { null }
        val bufW = if (rot % 180 == 0) proxy.width else proxy.height
        val bufH = if (rot % 180 == 0) proxy.height else proxy.width
        main.post { repeat(reacquired) { CameraMode.session?.reacquired() }; applyTracking(shown, res, move, sceneLost, src, up.w, up.h, bufW, bufH) }
    }

    /** Main thread. Live boxes replace the frozen frame while at least one box is found; none found, or all lost, goes back to the frozen frame. */
    private fun applyTracking(shown: CameraMode.Shown, res: List<BoxTracker.Tracked>, move: SceneTracker.Transform?, sceneLost: Boolean, src: OutputTransform?, gw: Int, gh: Int, bufW: Int, bufH: Int) {
        if (CameraMode.shown.value !== shown || trackedShown !== shown) return
        val gx = gw.toFloat() / shown.frame.width
        val gy = gh.toFloat() / shown.frame.height
        val placed = LiveBoxes.place(shown.answer.boxes.map { Box(it.box.x1 * gx, it.box.y1 * gy, it.box.x2 * gx, it.box.y2 * gy) }, res, move, gw, gh)
        val dst = preview.outputTransform
        if (placed.isNotEmpty() && src != null && dst != null) {
            everLocated = true
            val ct = CoordinateTransform(src, dst)
            val sx = bufW.toFloat() / gw
            val sy = bufH.toFloat() / gh
            val boxes = placed.map { t ->
                val o = shown.answer.boxes[t.index]
                val r = RectF(t.box.x1 * sx, t.box.y1 * sy, t.box.x2 * sx, t.box.y2 * sy)
                ct.mapRect(r)
                o.copy(box = Box(r.left, r.top, r.right, r.bottom))
            }
            if (!sceneCounted && placed.any { it.fromScene }) { sceneCounted = true; CameraMode.session?.sceneFollow() }
            if (!liveFollow) {
                liveFollow = true
                CameraMode.session?.liveFollow()
                AppLogger.i(TAG, "live boxes: following ${boxes.size} of ${shown.answer.boxes.size} (${placed.count { it.fromScene }} by the scene's movement)")
                frozen.visibility = View.GONE
                badge.visibility = View.GONE
            }
            overlay.show(shown.answer.copy(boxes = boxes, arrow = null), FrameMapping.IDENTITY)
            return
        }
        val gaveUp = ((res.isEmpty() || res.all { it.lost }) && sceneLost) || (!everLocated && SystemClock.elapsedRealtime() - trackStartedMs > ACQUIRE_MS)
        if (gaveUp) {
            if (liveFollow) CameraMode.session?.liveLost()
            AppLogger.i(TAG, if (liveFollow) "live boxes: lost, back to the frozen frame" else "live boxes: not found, staying on the frozen frame")
            stopTracking()
            if (liveFollow) {
                liveFollow = false
                frozen.visibility = View.VISIBLE
                badge.visibility = View.VISIBLE
                frozen.post { applyOverlay() }
            }
        }
    }

    private fun stopTracking() {
        trackerOn = false
        trackedShown = null
        analysisExecutor.execute { tracker.clear(); scene.clear() }
    }

    /**
     * Cuts the answered frame's boxes out of a luma grid the size of the live analysis grid
     * and starts following them. Skipped (the frame just stays frozen) when the live grid is not
     * known yet or has another shape than the frame.
     */
    private fun startTracking(s: CameraMode.Shown) {
        val gw = upGridW
        val gh = upGridH
        val fw = s.frame.width
        val fh = s.frame.height
        if (gw <= 0 || gh <= 0 || trackGridW <= 0 || kotlin.math.abs(fw.toFloat() / fh - gw.toFloat() / gh) > 0.05f) {
            AppLogger.i(TAG, "live boxes: not started (grid ${gw}x$gh, frame ${fw}x$fh)")
            return
        }
        everLocated = false
        sceneCounted = false
        reacquiredSeen = 0
        analysisExecutor.execute {
            try {
                val px = IntArray(gw * gh)
                Bitmap.createScaledBitmap(s.frame, gw, gh, true).getPixels(px, 0, gw, 0, 0, gw, gh)
                val ref = LumaGrid.fromArgb(px, gw, gh)
                val sx = gw.toFloat() / fw
                val sy = gh.toFloat() / fh
                val n = tracker.start(ref, s.answer.boxes.map { Box(it.box.x1 * sx, it.box.y1 * sy, it.box.x2 * sx, it.box.y2 * sy) })
                val bw = trackGridW
                val bh = trackGridH
                val bigPx = IntArray(bw * bh)
                Bitmap.createScaledBitmap(s.frame, bw, bh, true).getPixels(bigPx, 0, bw, 0, 0, bw, bh)
                val sn = scene.start(LumaGrid.fromArgb(bigPx, bw, bh), gw)
                AppLogger.i(TAG, "live boxes: $n of ${s.answer.boxes.size} boxes can be followed by patch, $sn scene features")
                if (n > 0 || sn > 0) {
                    trackStartedMs = SystemClock.elapsedRealtime()
                    trackedShown = s
                    trackerOn = true
                }
            } catch (e: Exception) {
                AppLogger.w(TAG, "live boxes: start failed: ${e.message}")
            }
        }
    }

    // ── zoom and focus ───────────────────────────────────────────────────

    /** A zoom or focus change: frames taken before it show the old view and are never sent. */
    private fun noteChange() {
        changeMs = SystemClock.elapsedRealtime()
    }

    /**
     * Pinch zooms, a tap focuses and meters at that point and holds it (disableAutoCancel). The
     * frozen answer used to swallow every touch: a pinch on it now goes back to the live view
     * first, a tap on it still does the same.
     */
    private fun installGestures() {
        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val z = shooter.zoomInfo() ?: return false
                val next = (z.current * d.scaleFactor).coerceIn(z.min, z.max)
                controller?.cameraControl?.setZoomRatio(next)
                tapped = null
                noteChange()
                return true
            }
        })
        val tap = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                val p = preview.meteringPointFactory.createPoint(e.x, e.y)
                tapped = p
                if (PhotoRoute.tapGoesLive(CameraMode.shown.value != null)) onFrozenTap()
                try { controller?.cameraControl?.startFocusAndMetering(ZoomShooter.action(p, userTap = true)) } catch (_: Exception) { }
                noteChange()
                return true
            }
        })
        preview.setOnTouchListener { _, ev ->
            scale.onTouchEvent(ev)
            if (!scale.isInProgress) tap.onTouchEvent(ev)
            true
        }
        frozen.setOnTouchListener { _, ev ->
            if (ev.pointerCount > 1) CameraMode.goLive()
            false
        }
    }

    /** Main thread. Centre (or tapped) focus and metering, then a frame newer than the settle. */
    private fun settleForLook(done: () -> Unit) {
        shooter.prepare(null, tapped) {
            noteChange()
            val deadline = SystemClock.elapsedRealtime() + WatchPolicy.settleWaitMs(level)
            lateinit var poll: Runnable
            poll = Runnable {
                if (recent.bestSince(changeMs) != null || SystemClock.elapsedRealtime() >= deadline) done() else main.postDelayed(poll, 50L)
            }
            poll.run()
        }
    }

    private fun zoomCommand(cmd: CameraModeCommand, done: (CameraMode.ZoomChange?) -> Unit) {
        val z = shooter.zoomInfo() ?: return done(null)
        val next = ZoomSteps.next(cmd, z.current, z.min, z.max) ?: return done(null)
        tapped = null
        noteChange()
        shooter.setZoom(next) {
            shooter.prepare(null) { noteChange(); done(CameraMode.ZoomChange(z.current, next, z.max)) }
        }
    }

    /** Main thread: zoom to [ratio], focus, one full-resolution still, then back to the zoom it had. */
    private fun zoomedStill(ratio: Float, done: (RawStill?) -> Unit) {
        val c = controller
        val before = shooter.zoomInfo()?.current
        if (c == null || before == null) return done(null)
        shooter.shoot({ ex, cb -> c.takePicture(ex, cb) }, ratio) { raw ->
            noteChange()
            tapped = null
            shooter.setZoom(before) { noteChange(); done(raw) }
        }
    }

    private fun upright(b: Bitmap, degrees: Int): Bitmap {
        if (degrees % 360 == 0) return b
        val m = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    private val source = object : CameraMode.FrameSource {
        override fun frame(endOfSpeechMs: Long): Bitmap? =
            recent.pick(changeMs, endOfSpeechMs)?.let { (b, rot) -> upright(b, rot) }

        override fun settle(done: () -> Unit) { main.post { settleForLook(done) } }

        override fun burst(config: BurstPicker.Config, done: (List<Bitmap>?) -> Unit) {
            val once = pendingBursts.track(done)
            main.post { startBurst(config, once) }
        }

        override fun zoomInfo(): ZoomInfo? = shooter.zoomInfo()

        override fun zoom(cmd: CameraModeCommand, done: (CameraMode.ZoomChange?) -> Unit) {
            val once = pendingZooms.track(done)
            main.post { zoomCommand(cmd, once) }
        }

        override fun zoomShoot(ratio: Float, done: (RawStill?) -> Unit) {
            val once = pendingZoomShots.track(done)
            main.post { zoomedStill(ratio, once) }
        }

        override fun still(done: (Bitmap?) -> Unit) {
            val c = controller ?: return done(null)
            val once = pendingStills.track(done)
            main.post {
                c.takePicture(stillExecutor, object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        val out = try {
                            val buf = image.planes[0].buffer
                            val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = STILL_SAMPLE })
                                ?.let { upright(it, image.imageInfo.rotationDegrees) }
                        } catch (e: Throwable) {
                            AppLogger.w(TAG, "still decode failed: ${e.message}")
                            null
                        } finally {
                            image.close()
                        }
                        main.post { once(out) }
                    }

                    override fun onError(e: ImageCaptureException) {
                        AppLogger.w(TAG, "still failed: ${e.imageCaptureError}")
                        main.post { once(null) }
                    }
                })
            }
        }

        override fun savePhoto(done: (Uri?) -> Unit) {
            val c = controller ?: return done(null)
            val once = pendingPhotos.track(done)
            main.post {
                c.takePicture(VoicePhoto.galleryOutput(this@CameraActivity), ContextCompat.getMainExecutor(this@CameraActivity),
                    object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(r: ImageCapture.OutputFileResults) = once(r.savedUri)
                        override fun onError(e: ImageCaptureException) {
                            AppLogger.w(TAG, "photo failed: ${e.imageCaptureError}")
                            once(null)
                        }
                    })
            }
        }
    }

    private fun showAnswer(s: CameraMode.Shown?) {
        main.removeCallbacks(unfreeze)
        if (trackerOn || trackedShown != null || liveFollow) { stopTracking(); liveFollow = false }
        if (s == null) {
            frozen.visibility = View.GONE
            frozen.setImageDrawable(null)
            badge.visibility = View.GONE
            banner.visibility = View.GONE
            caption.visibility = View.GONE
            overlay.show(null, FrameMapping.IDENTITY)
            return
        }
        shownFrame = if (s.frames.size > 1) s.answer.frameToShow.coerceIn(1, s.frames.size) else 1
        frozen.setImageBitmap(s.frames.getOrNull(shownFrame - 1) ?: s.frame)
        frozen.visibility = View.VISIBLE
        badge.visibility = View.VISIBLE
        setBadge(s)
        banner.text = s.answer.banner ?: ""
        banner.visibility = if (s.answer.banner != null) View.VISIBLE else View.GONE
        caption.text = s.answer.spokenText
        caption.visibility = View.VISIBLE
        frozen.post { applyOverlay() }
        main.postDelayed(unfreeze, FREEZE_MS)
        // Live boxes follow one view; a burst answer is about several, so its boxes stay on their pictures.
        if (settings.isCameraBoxesFollow() && s.answer.boxes.isNotEmpty() && s.frames.size <= 1) startTracking(s)
    }

    private fun setBadge(s: CameraMode.Shown) {
        badge.text = if (s.frames.size > 1) getString(R.string.camera_frozen_badge_burst, shownFrame, s.frames.size) else getString(R.string.camera_frozen_badge)
    }

    /** A tap on the frozen answer: the next picture of a burst, then back to the live view. */
    private fun onFrozenTap() {
        val s = CameraMode.shown.value ?: return
        val next = FrameCycle.next(shownFrame, s.frames.size)
        if (next == null) { CameraMode.goLive(); return }
        shownFrame = next
        frozen.setImageBitmap(s.frames[next - 1])
        setBadge(s)
        main.removeCallbacks(unfreeze)
        main.postDelayed(unfreeze, FREEZE_MS)
        frozen.post { applyOverlay() }
    }

    /**
     * Main thread. Collects the burst's frames until the picker says it is over (cap, window, or the
     * view held still), then hands them over upright, in the order taken.
     */
    private fun startBurst(config: BurstPicker.Config, done: (List<Bitmap>?) -> Unit) {
        val picker = BurstPicker<Pair<Bitmap, Int>>(SystemClock.elapsedRealtime(), config)
        burstPicker = picker
        lateinit var poll: Runnable
        poll = Runnable {
            if (picker.done(SystemClock.elapsedRealtime())) {
                if (burstPicker === picker) burstPicker = null
                val out = picker.result().map { (b, rot) -> upright(b, rot) }
                AppLogger.i(TAG, "burst: ${out.size} frame(s) kept")
                done(out)
            } else main.postDelayed(poll, 100L)
        }
        main.postDelayed(poll, 100L)
    }

    /** The boxes go through the frozen ImageView's own matrix, so they sit exactly on the drawn picture. */
    private fun applyOverlay() {
        val s = CameraMode.shown.value ?: return
        if (frozen.visibility != View.VISIBLE || frozen.width == 0) return
        val v = FloatArray(9)
        frozen.imageMatrix.getValues(v)
        // The overlay covers the ImageView exactly; only its padding (none) would shift the content.
        v[2] = v[2] + frozen.paddingLeft.toFloat()
        v[5] = v[5] + frozen.paddingTop.toFloat()
        overlay.show(s.answer, FrameMapping.fromMatrixValues(v), shownFrame)
    }

    private fun showStatus(st: CameraMode.Status) {
        val colour = when (st) {
            CameraMode.Status.IDLE -> Color.GRAY
            CameraMode.Status.SENT -> Color.rgb(0xFF, 0xC4, 0x00)
            CameraMode.Status.THINKING -> Color.rgb(0x1E, 0x88, 0xE5)
        }
        (dot.background as? GradientDrawable)?.setColor(colour)
        dot.contentDescription = when (st) {
            CameraMode.Status.IDLE -> getString(R.string.camera_status_idle)
            CameraMode.Status.SENT -> "Frame sent"
            CameraMode.Status.THINKING -> AssistantNameUi.personalize(this, "Isaac is looking")
        }
    }

    private fun battery(): Int = try {
        (getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    } catch (_: Exception) { -1 }

    /** Read once per tick and shared: the API answers NaN to a second call in quick succession. */
    private fun readHeadroom(): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return Float.NaN
        return (getSystemService(Context.POWER_SERVICE) as PowerManager).getThermalHeadroom(10)
    }

    /**
     * Spec §3.8: thermal status and frames sent go to the diagnostic log when the status changes
     * and once a minute.
     */
    private fun logThermal(force: Boolean, headroom: Float = readHeadroom()) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val status = pm.currentThermalStatus
        val now = SystemClock.elapsedRealtime()
        if (!force && status == lastThermal && now - lastThermalLogMs < 60_000L) return
        lastThermal = status
        CameraMode.session?.thermal(status)
        lastThermalLogMs = now
        AppLogger.i(TAG, "thermal status=$status headroom=${"%.2f".format(headroom)} frames=${CameraMode.framesSent} battery=${battery()}%")
    }

    override fun onStart() {
        super.onStart()
        visible = true
        CameraMode.resumed(source)
    }

    /** Stopped (locked, or another app in front): the buffered frames are dropped and camera mode is off until onStart. */
    override fun onStop() {
        AppLogger.i(TAG, "camera screen stopped (finishing=$isFinishing)")
        visible = false
        recent.clear()
        gate.reset()
        stopTracking()
        CameraMode.paused(source)
        super.onStop()
    }

    override fun onDestroy() {
        // Before the posts are dropped: a shot posted but not taken would otherwise never
        // answer, and the service waited on it with the mic shut.
        pendingPhotos.failAll()
        pendingStills.failAll()
        pendingZoomShots.failAll()
        pendingZooms.failAll()
        pendingBursts.failAll()
        burstPicker = null
        main.removeCallbacksAndMessages(null)
        logWatchStats(force = true)
        logSession(force = true)
        // 2026-11-06 19:48:42 camera mode went off 11 s after opening with no reason logged: say who ended it.
        AppLogger.i(TAG, "camera mode off: wanted=${CameraMode.wanted.value} frames=${CameraMode.framesSent} battery $batteryAtOpen% -> ${battery()}% finishing=$isFinishing config=$isChangingConfigurations" + " reason=${leaveReason ?: if (isFinishing) "none logged (system, task swipe or another app)" else "not finishing"}")
        CameraMode.closed(source)
        controller?.clearImageAnalysisAnalyzer()
        analysisExecutor.shutdown()
        stillExecutor.shutdown()
        recent.clear()
        super.onDestroy()
    }
}

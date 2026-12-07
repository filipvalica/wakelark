package app.wakelark.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import app.wakelark.util.AppLogger
import java.util.concurrent.Executors

/**
 * The camera held open for one "take a picture of that sign": no screen, bound to the service,
 * so it works with Maps in front on a dash mount. It stays bound for up to two stills (a wide
 * one, then one zoomed toward the target) and is released by [close]. A throwaway analysis
 * stream keeps a repeating request alive, which zoom and autofocus need [unverified on device];
 * the frames are dropped unread. All calls on the main thread.
 */
class OneShotLook private constructor(
    private val provider: ProcessCameraProvider,
    private val capture: ImageCapture,
    private val analysis: ImageAnalysis,
    private val camera: Camera,
    context: Context,
) {
    companion object {
        private const val TAG = "OneShotLook"
        private val executor = Executors.newSingleThreadExecutor()
        /** About three frames a second, as camera mode's stream. */
        private const val FRAME_EVERY_MS = 330L

        /** [done] gets null when the camera cannot be bound. */
        fun open(context: Context, owner: LifecycleOwner, done: (OneShotLook?) -> Unit) {
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener({
                try {
                    val p = future.get()
                    val ic = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
                    @Suppress("DEPRECATION")
                    val ia = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setTargetResolution(android.util.Size(1280, 960)).build()
                    val cam = p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, ic, ia)
                    val look = OneShotLook(p, ic, ia, cam, context)
                    ia.setAnalyzer(executor) { look.analyze(it) }
                    done(look)
                } catch (e: Exception) {
                    AppLogger.e(TAG, "camera unavailable", e)
                    done(null)
                }
            }, ContextCompat.getMainExecutor(context))
        }
    }

    private val shooter = ZoomShooter({ camera.cameraControl }, { camera.cameraInfo }, Handler(Looper.getMainLooper()), ContextCompat.getMainExecutor(context))
    private var closed = false

    /** The burst in progress, fed from the analysis stream (null otherwise: frames are dropped unread). */
    @Volatile private var picker: BurstPicker<Bitmap>? = null
    @Volatile private var lastConsideredMs = 0L

    /** On the analysis thread: about three frames a second go to the burst picker, the rest are dropped. */
    private fun analyze(proxy: ImageProxy) {
        try {
            val p = picker ?: return
            val now = SystemClock.elapsedRealtime()
            if (now - lastConsideredMs < FRAME_EVERY_MS) return
            lastConsideredMs = now
            val plane = proxy.planes[0]
            val grid = LumaGrid.fromPlane(proxy.width, proxy.height, plane.rowStride, plane.pixelStride, plane.buffer.limit(), 160) { plane.buffer.get(it).toInt() and 0xff }
            val score = grid.sharpness()
            val raw = proxy.toBitmap()
            val rot = proxy.imageInfo.rotationDegrees
            val upright = if (rot % 360 == 0) raw else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(rot.toFloat()) }, true)
            p.offer(now, score, grid.shrink(64, 48), upright)
        } catch (e: Exception) {
            AppLogger.w(TAG, "burst frame failed: ${e.message}")
        } finally {
            proxy.close()
        }
    }

    /**
     * A burst look with no screen: the sharp, distinct upright frames seen over the config's window
     * (BurstPicker), in order taken. [done] runs once on the main thread; empty when the stream gave none.
     */
    fun burst(config: BurstPicker.Config, done: (List<Bitmap>) -> Unit) {
        if (closed) { done(emptyList()); return }
        val pk = BurstPicker<Bitmap>(SystemClock.elapsedRealtime(), config)
        picker = pk
        val main = Handler(Looper.getMainLooper())
        lateinit var poll: Runnable
        poll = Runnable {
            if (closed) { picker = null; done(emptyList()) }
            else if (pk.done(SystemClock.elapsedRealtime())) { picker = null; done(pk.result()) }
            else main.postDelayed(poll, 100L)
        }
        main.postDelayed(poll, 100L)
    }

    /** One full-size still: to Pictures/Wakelark when [toGallery], else a temp file in the cache (delete it with VoicePhoto.discardTemp). Null on failure. */
    fun savePhoto(context: Context, toGallery: Boolean = true, done: (android.net.Uri?) -> Unit) {
        if (closed) { done(null); return }
        val out = if (toGallery) VoicePhoto.galleryOutput(context) else VoicePhoto.tempOutput(context)
        capture.takePicture(out, ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(r: ImageCapture.OutputFileResults) = done(VoicePhoto.savedUri(r, out, toGallery))
            override fun onError(e: ImageCaptureException) { AppLogger.w(TAG, "photo failed: ${e.imageCaptureError}"); done(null) }
        })
    }

    fun zoomInfo(): ZoomInfo? = shooter.zoomInfo()

    /** A full-resolution still at [ratio] (null: the current zoom), after focus and metering settle. */
    fun shoot(ratio: Float?, done: (RawStill?) -> Unit) {
        if (closed) { done(null); return }
        shooter.shoot({ ex, cb -> capture.takePicture(ex, cb) }, ratio, done)
    }

    fun close() {
        if (closed) return
        closed = true
        picker = null
        try { analysis.clearAnalyzer() } catch (_: Exception) { }
        try { provider.unbind(capture, analysis) } catch (_: Exception) { }
    }
}

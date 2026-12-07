package app.wakelark.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.os.Handler
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraInfo
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.MeteringPoint
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import app.wakelark.util.AppLogger
import java.util.concurrent.Executor

/** A full-resolution still as the camera delivered it: JPEG bytes in sensor orientation plus the turn that makes it upright. */
class RawStill(val jpeg: ByteArray, val rotation: Int)

/** Zoom range of the camera in use; [current] is the ratio right now. */
data class ZoomInfo(val current: Float, val min: Float, val max: Float)

/**
 * Zoom, focus and a full-resolution still on a bound camera, shared by the camera screen
 * (LifecycleCameraController) and the one-shot path (service-bound ImageCapture). The view is
 * zoomed about its centre, focus and metering go to the centre (or a tapped point); only a
 * tap keeps its lock, a look's settle releases it after the frame. All calls on the main thread.
 */
class ZoomShooter(
    private val control: () -> CameraControl?,
    private val info: () -> CameraInfo?,
    private val main: Handler,
    private val mainExecutor: Executor,
) {
    companion object {
        private const val TAG = "ZoomShooter"
        /** Focus and metering get this long to settle before the picture is taken anyway. */
        const val FOCUS_CAP_MS = 600L
        private const val ZOOM_CAP_MS = 300L
        /** Long side of what is sent after a zoom; smaller keeps the upload and the model's token cost sane. */
        const val SEND_LONG_SIDE = 1600

        fun center(): MeteringPoint = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(0.5f, 0.5f)

        /**
         * [userTap]: the user chose this point, so the lock is kept. A look's own settle only needs focus
         * for the next frame or still, so it auto-cancels and the camera returns to continuous focus;
         * with the lock kept, the live preview and watch frames stayed soft or dark on the old distance.
         */
        fun action(point: MeteringPoint, userTap: Boolean = false): FocusMeteringAction =
            FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE).apply {
                if (userTap) disableAutoCancel()
            }.build()

        /** JPEG bytes of a captured still, then the proxy is closed. */
        fun rawOf(image: ImageProxy): RawStill? = try {
            val buf = image.planes[0].buffer
            val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
            RawStill(bytes, image.imageInfo.rotationDegrees)
        } catch (e: Throwable) {
            AppLogger.w(TAG, "still read failed: ${e.message}")
            null
        } finally {
            image.close()
        }

        /** Upright size of a still without decoding it. */
        fun uprightSize(raw: RawStill): Pair<Int, Int>? {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw.jpeg, 0, raw.jpeg.size, o)
            if (o.outWidth <= 0 || o.outHeight <= 0) return null
            return if (raw.rotation % 180 == 0) o.outWidth to o.outHeight else o.outHeight to o.outWidth
        }

        /** The whole still, upright, with its long side no more than about [maxLong] (sampled while decoding, so the heap never holds the full image). */
        fun decodeUpright(raw: RawStill, maxLong: Int): Bitmap? {
        return try {
            val (uw, uh) = uprightSize(raw) ?: return null
            val opts = BitmapFactory.Options().apply { inSampleSize = ZoomPlan.sampleFor(uw, uh, maxLong) }
            BitmapFactory.decodeByteArray(raw.jpeg, 0, raw.jpeg.size, opts)?.let { upright(it, raw.rotation).let { b -> fitLong(b, maxLong) } }
        } catch (e: Throwable) {
            AppLogger.w(TAG, "decode failed: ${e.message}")
            null
        }
    }

        /** Just the [crop] of the still, from the full-resolution pixels, upright, long side at most [SEND_LONG_SIDE]. */
        fun decodeCrop(raw: RawStill, crop: ZoomPlan.NormBox): Bitmap? {
        return try {
            val (uw, uh) = uprightSize(raw) ?: return null
            val r = ZoomPlan.sensorRect(crop, uw, uh, raw.rotation)
            val decoder = BitmapRegionDecoder.newInstance(raw.jpeg, 0, raw.jpeg.size, false)
            try {
                val opts = BitmapFactory.Options().apply { inSampleSize = ZoomPlan.sampleFor(r.r - r.l, r.b - r.t, SEND_LONG_SIDE) }
                decoder?.decodeRegion(android.graphics.Rect(r.l, r.t, r.r, r.b), opts)?.let { fitLong(upright(it, raw.rotation), SEND_LONG_SIDE) }
            } finally {
                decoder?.recycle()
            }
        } catch (e: Throwable) {
            AppLogger.w(TAG, "crop decode failed: ${e.message}")
            null
        }
    }

        private fun upright(b: Bitmap, degrees: Int): Bitmap {
            if (degrees % 360 == 0) return b
            return Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
        }

        private fun fitLong(b: Bitmap, maxLong: Int): Bitmap {
            val long = maxOf(b.width, b.height)
            if (long <= maxLong) return b
            val s = maxLong.toFloat() / long
            return Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true)
        }
    }

    fun zoomInfo(): ZoomInfo? {
        val z = info()?.zoomState?.value ?: return null
        if (z.maxZoomRatio <= 0f) return null
        return ZoomInfo(z.zoomRatio, z.minZoomRatio, z.maxZoomRatio)
    }

    /** Sets the ratio (when not null), then focuses and meters at [point] (centre by default); [done] runs once, after both or the caps. */
    fun prepare(ratio: Float?, point: MeteringPoint? = null, done: () -> Unit) {
        var finished = false
        lateinit var cap: Runnable
        fun finish() {
            if (finished) return
            finished = true
            main.removeCallbacks(cap)
            done()
        }
        cap = Runnable { finish() }
        val c = control()
        if (c == null) { finish(); return }
        main.postDelayed(cap, (if (ratio != null) ZOOM_CAP_MS else 0L) + FOCUS_CAP_MS)
        fun focus() {
            try {
                c.startFocusAndMetering(action(point ?: center())).addListener({ finish() }, mainExecutor)
            } catch (e: Exception) {
                AppLogger.w(TAG, "focus failed: ${e.message}")
                finish()
            }
        }
        if (ratio == null) { focus(); return }
        try {
            c.setZoomRatio(ratio).addListener({ focus() }, mainExecutor)
        } catch (e: Exception) {
            AppLogger.w(TAG, "zoom failed: ${e.message}")
            finish()
        }
    }

    fun setZoom(ratio: Float, done: () -> Unit) {
        val c = control()
        if (c == null) { done(); return }
        try { c.setZoomRatio(ratio).addListener({ done() }, mainExecutor) } catch (e: Exception) { done() }
    }

    /** Zoom, settle, then one full-resolution still. [done] gets null on any failure. */
    fun shoot(capture: (Executor, ImageCapture.OnImageCapturedCallback) -> Unit, ratio: Float?, done: (RawStill?) -> Unit) {
        prepare(ratio) {
            try {
                capture(mainExecutor, object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) = done(rawOf(image))
                    override fun onError(e: ImageCaptureException) {
                        AppLogger.w(TAG, "zoomed still failed: ${e.imageCaptureError}")
                        done(null)
                    }
                })
            } catch (e: Exception) {
                AppLogger.w(TAG, "zoomed still failed: ${e.message}")
                done(null)
            }
        }
    }
}

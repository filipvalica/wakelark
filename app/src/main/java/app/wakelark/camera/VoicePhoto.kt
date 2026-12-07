package app.wakelark.camera

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import app.wakelark.util.AppLogger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One still from the back camera, with no preview, saved full size to Pictures/Wakelark.
 * Runs from the voice service, which must hold a camera foreground-service type: Android
 * only grants that while the app is on screen, so after a reboot the camera works once the
 * app has been opened.
 */
object VoicePhoto {
    private const val TAG = "VoicePhoto"
    private const val TIMEOUT_MS = 12_000L
    const val ALBUM = "Wakelark"

    sealed class Result {
        data class Saved(val uri: Uri) : Result()
        data class Failed(val reason: String) : Result()
    }

    fun hasPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /** Where a voice photo goes: Pictures/Wakelark. Also used by camera mode's "take a photo". */
    fun galleryOutput(context: Context): ImageCapture.OutputFileOptions {
        val name = "Wakelark_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return ImageCapture.OutputFileOptions.Builder(context.contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, galleryValues(name)).build()
    }

    /** A new jpeg row in Pictures/Wakelark; also used by [LookGallery.save]. */
    fun galleryValues(displayName: String) = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$ALBUM")
    }

    /** Where a finished capture ended up: the gallery uri, else the cache file of a [tempOutput]. */
    fun savedUri(r: ImageCapture.OutputFileResults, out: ImageCapture.OutputFileOptions, toGallery: Boolean): Uri? =
        r.savedUri ?: if (toGallery) null else out.file?.let { Uri.fromFile(it) }

    /**
     * Output for a picture that only goes to the assistant when the gallery copy is switched off:
     * a file in the app's cache, removed with [discardTemp] once it is attached.
     */
    fun tempOutput(context: Context): ImageCapture.OutputFileOptions {
        val dir = java.io.File(context.cacheDir, "look_tmp").apply { mkdirs() }
        return ImageCapture.OutputFileOptions.Builder(java.io.File(dir, "look_${System.currentTimeMillis()}.jpg")).build()
    }

    /** Deletes a [tempOutput] file; does nothing for a gallery uri. */
    fun discardTemp(uri: Uri?) {
        if (uri?.scheme != "file") return
        try { java.io.File(uri.path ?: return).delete() } catch (_: Exception) { }
    }

    /** [done] runs on the main thread, exactly once. [toGallery] false: the picture is not left in the gallery (GalleryCopy). */
    fun take(context: Context, owner: LifecycleOwner, toGallery: Boolean = true, done: (Result) -> Unit) {
        if (!hasPermission(context)) { done(Result.Failed("no camera permission")); return }
        val main = Handler(Looper.getMainLooper())
        var finished = false
        var provider: ProcessCameraProvider? = null
        var capture: ImageCapture? = null
        fun finish(r: Result) {
            if (finished) return
            finished = true
            main.removeCallbacksAndMessages(null)
            try { capture?.let { provider?.unbind(it) } } catch (_: Exception) { }
            AppLogger.i(TAG, if (r is Result.Saved) "photo saved: ${r.uri}" else "photo failed: ${(r as Result.Failed).reason}")
            done(r)
        }
        main.postDelayed({ finish(Result.Failed("camera timed out")) }, TIMEOUT_MS)
        val t0 = System.currentTimeMillis()
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (finished) return@addListener   // timed out before the camera was ready: do not bind it now
            try {
                val p = future.get().also { provider = it }
                val ic = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build().also { capture = it }
                p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, ic)
                val out = if (toGallery) galleryOutput(context) else tempOutput(context)
                ic.takePicture(out, ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(r: ImageCapture.OutputFileResults) {
                        AppLogger.i(TAG, "captured in ${System.currentTimeMillis() - t0}ms")
                        val uri = savedUri(r, out, toGallery)
                        if (finished) {   // the user was told it failed: drop the late file
                            if (!toGallery) discardTemp(uri)
                            return
                        }
                        finish(if (uri != null) Result.Saved(uri) else Result.Failed("no file written"))
                    }
                    override fun onError(e: ImageCaptureException) {
                        AppLogger.e(TAG, "capture error ${e.imageCaptureError}", e)
                        finish(Result.Failed(e.message ?: "capture error"))
                    }
                })
            } catch (e: Exception) {
                AppLogger.e(TAG, "camera unavailable", e)
                finish(Result.Failed(e.message ?: "camera unavailable"))
            }
        }, ContextCompat.getMainExecutor(context))
    }
}

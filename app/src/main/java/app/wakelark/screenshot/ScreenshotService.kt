package app.wakelark.screenshot

import android.accessibilityservice.AccessibilityService
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import app.wakelark.camera.GalleryCopy
import app.wakelark.util.AppLogger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Takes a screenshot on request and does nothing else. It declares only the screenshot
 * capability (res/xml/screenshot_service.xml): it asks for no window content, no events and
 * no gestures, and ignores every event it is sent. Android 11+ (takeScreenshot); a
 * MediaProjection grant would need a fresh consent dialog each session on Android 14, which a
 * phone on a dash mount cannot answer.
 */
class ScreenshotService : AccessibilityService() {
    override fun onServiceConnected() { instance = this; AppLogger.i(TAG, "screen access on") }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) { }
    override fun onInterrupt() { }
    override fun onUnbind(intent: android.content.Intent?): Boolean { instance = null; AppLogger.i(TAG, "screen access off"); return super.onUnbind(intent) }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

    sealed class Result {
        /** [bitmap] is the screen (the caller attaches it, then recycles it); [uri] is the gallery copy, or null when copies are off. */
        data class Shot(val uri: Uri?, val bitmap: Bitmap) : Result()
        data class Failed(val reason: String) : Result()
    }

    companion object {
        private const val TAG = "ScreenshotService"
        const val ALBUM = "Wakelark"
        @Volatile private var instance: ScreenshotService? = null

        fun isConnected() = instance != null

        /** The bound service as a context, for starting a screen from the background (navigation/ActivityStarter); null when off. */
        fun serviceContext(): Context? = instance

        /** On in Android's accessibility settings (the service may still be starting). */
        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val setting = try { Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) } catch (_: Exception) { null }
            return ScreenAccess.isListed(setting, context.packageName, ScreenshotService::class.java.name)
        }

        fun settingsIntent() = android.content.Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)

        private val work = java.util.concurrent.Executors.newSingleThreadExecutor()
        private val main = android.os.Handler(android.os.Looper.getMainLooper())

        /**
         * Captures the whole screen as it is now; saves a copy to Pictures/Wakelark only when [saveCopy] is on.
         * The bitmap copy, the JPEG write and the gallery insert run on a worker thread, not the main one.
         * [done] runs on the main thread, once.
         */
        fun capture(context: Context, saveCopy: Boolean, done: (Result) -> Unit) {
            val svc = instance
            if (svc == null) { done(Result.Failed("service not connected")); return }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) { done(Result.Failed("needs Android 11")); return }
            val app = context.applicationContext
            fun post(r: Result) { main.post { done(r) } }
            try {
                svc.takeScreenshot(Display.DEFAULT_DISPLAY, work, object : TakeScreenshotCallback {
                    override fun onSuccess(shot: ScreenshotResult) {
                        var hw: Bitmap? = null
                        var bmp: Bitmap? = null
                        try {
                            hw = Bitmap.wrapHardwareBuffer(shot.hardwareBuffer, shot.colorSpace)
                            val copy = hw?.copy(Bitmap.Config.ARGB_8888, false).also { bmp = it }
                            if (copy == null) { post(Result.Failed("no bitmap")); return }
                            // A failed gallery copy must not drop a good screenshot.
                            val uri = try { GalleryCopy.ifEnabled(saveCopy) { save(app, copy) } } catch (e: Exception) {
                                AppLogger.w(TAG, "gallery copy failed: ${e.javaClass.simpleName}")
                                null
                            }
                            post(Result.Shot(uri, copy))
                        } catch (e: Exception) {
                            try { bmp?.recycle() } catch (_: Exception) { }
                            AppLogger.e(TAG, "screenshot decode failed", e)
                            post(Result.Failed(e.message ?: "decode failed"))
                        } finally {
                            try { hw?.recycle() } catch (_: Exception) { }
                            try { shot.hardwareBuffer.close() } catch (_: Exception) { }
                        }
                    }
                    override fun onFailure(errorCode: Int) {
                        AppLogger.w(TAG, "takeScreenshot failed: $errorCode")
                        post(Result.Failed("error $errorCode"))
                    }
                })
            } catch (e: Exception) {
                AppLogger.e(TAG, "takeScreenshot threw", e)
                done(Result.Failed(e.message ?: "failed"))
            }
        }

        private fun save(context: Context, bmp: Bitmap): Uri? {
            val name = "Wakelark_screen_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$ALBUM")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            return try {
                val ok = resolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) } == true
                if (!ok) {
                    AppLogger.w(TAG, "screenshot copy not written")
                    resolver.delete(uri, null, null)
                    return null
                }
                uri
            } catch (e: Exception) {
                AppLogger.e(TAG, "could not write screenshot", e)
                try { resolver.delete(uri, null, null) } catch (_: Exception) { }
                null
            }
        }
    }
}

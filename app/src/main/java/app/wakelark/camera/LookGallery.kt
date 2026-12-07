package app.wakelark.camera

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import app.wakelark.util.AppLogger
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * A copy of a frame sent from camera mode, or of a zoomed picture, in Pictures/Wakelark next to
 * the voice photos ("welcome to save a copy of every snap"). The bytes are exactly what was sent.
 */
object LookGallery {
    private const val TAG = "LookGallery"

    fun fileName(epochMs: Long, tag: String, tz: TimeZone = TimeZone.getDefault()): String =
        "Wakelark_" + tag + "_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).apply { timeZone = tz }.format(Date(epochMs))

    /** Most answered stills kept in [stillsDir]; older ones are deleted as new ones arrive. */
    const val MAX_STILLS = 200

    /**
     * Camera-mode stills that produced an answer. Not the shared gallery: the
     * app's own folder, Android/data/<package>/files/CameraStills on the phone's storage, with a
     * .nomedia file so no gallery app indexes it. Reachable over USB (file transfer) and by the
     * app's own storage tools; the on-device Files app cannot open Android/data on newer Android.
     */
    fun stillsDir(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "CameraStills").also {
            it.mkdirs()
            File(it, ".nomedia").let { f -> if (!f.exists()) f.createNewFile() }
        }

    /** The names to delete so at most [max] stills remain; file names sort oldest first (see [fileName]). */
    fun excess(names: List<String>, max: Int = MAX_STILLS): List<String> =
        names.filter { it.endsWith(".jpg") }.sorted().let { it.take((it.size - max).coerceAtLeast(0)) }

    /** The saved file, or null (no space, no access); never throws. */
    fun saveStill(context: Context, jpeg: ByteArray, tag: String = "still"): File? = try {
        val dir = stillsDir(context)
        val f = File(dir, fileName(System.currentTimeMillis(), tag) + ".jpg")
        f.writeBytes(jpeg)
        excess(dir.list()?.toList().orEmpty()).forEach { File(dir, it).delete() }
        f
    } catch (e: Throwable) {
        AppLogger.w(TAG, "still save failed: ${e.message}")
        null
    }

    /** [save] only when the copies setting is on (GalleryCopy). */
    fun saveIfEnabled(enabled: Boolean, context: Context, jpeg: ByteArray, tag: String = "look"): Uri? =
        GalleryCopy.ifEnabled(enabled) { save(context, jpeg, tag) }

    /** The saved picture's uri, or null (no space, no access); never throws. */
    fun save(context: Context, jpeg: ByteArray, tag: String = "look"): Uri? = try {
        val resolver = context.contentResolver
        val q = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val values = VoicePhoto.galleryValues(fileName(System.currentTimeMillis(), tag)).apply { if (q) put(MediaStore.Images.Media.IS_PENDING, 1) }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (uri == null) null else {
            val ok = try { resolver.openOutputStream(uri)?.use { it.write(jpeg); true } == true } catch (e: Exception) { false }
            if (!ok) {   // no empty or truncated row left in the gallery
                resolver.delete(uri, null, null)
                null
            } else {
                if (q) resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                uri
            }
        }
    } catch (e: Throwable) {
        AppLogger.w(TAG, "gallery copy failed: ${e.message}")
        null
    }
}

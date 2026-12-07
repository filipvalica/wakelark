package app.wakelark.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.media.ExifInterface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.ByteArrayOutputStream

/**
 * Photos waiting to go out with the next message, typed OR spoken (attach
 * or share a photo by hand, then ask about it hands-free). Whichever send path
 * fires next takes them, so the photo rides on the next turn whatever started it.
 * Each photo is downscaled to JPEG here so a 12 MP camera shot is a few hundred KB,
 * not a multi-megabyte request body.
 */
object PendingAttachments {
    private const val TAG = "PendingAttachments"
    const val MAX_PHOTOS = 3
    /** A burst look (several frames of one pan) may fill one more than a hand-picked set. */
    const val MAX_BURST = 4

    /**
     * The assistant's vision limits, so nothing the server would throw away is uploaded.
     * Claude 4.7 and later models read up to 2576 px on the long side and up to 4784 visual
     * tokens, one token per 28x28 px patch (about 3.75 MP). The old 1568 px cap was the limit of
     * earlier models: 2026-10-28 20:30:13, three shelf photos went out at 1568x882, about 1800
     * tokens, 38% of what the model accepts, and it answered "I can't read the small label
     * text". A 12 MP 4:3 shot now goes out at about 2230x1670 (just under the token cap), a 16:9
     * one at 2576x1449; at quality 85 that is roughly 0.8-1.3 MB each, so three photos stay
     * under about 5 MB of request body. On a model with the older limits the server simply
     * scales it down again.
     */
    const val MAX_LONG_SIDE = 2576
    const val MAX_VISUAL_TOKENS = 4784
    private const val PATCH = 28
    private const val JPEG_QUALITY = 85

    /** [source] is where the photo came from, kept so the chat can show it afterwards. */
    class Photo(val jpeg: ByteArray, val source: Uri)

    private val photos = mutableListOf<Photo>()
    private val _count = MutableStateFlow(0)
    val count: StateFlow<Int> = _count

    fun add(context: Context, uri: Uri): Boolean {
        if (synchronized(this) { photos.size >= MAX_PHOTOS }) return false
        // The decode, scale and compress take seconds for a 12 MP photo: not under the lock the chip and send path share.
        val jpeg = encode(context, uri) ?: return false
        synchronized(this) {
            if (photos.size >= MAX_PHOTOS) return false
            photos.add(Photo(jpeg, uri))
            _count.value = photos.size
            AppLogger.i(TAG, "photo attached (${jpeg.size / 1024} KB), ${photos.size} pending")
            return true
        }
    }

    /**
     * A picture that exists only in memory (a screenshot with gallery copies switched off). Scaled
     * and encoded like any other attachment; [source] is the gallery copy when there is one.
     */
    @Synchronized
    fun addBitmap(bitmap: Bitmap, source: Uri? = null, max: Int = MAX_PHOTOS): Boolean {
        if (photos.size >= max) return false
        return try {
            val (w, h) = targetSize(bitmap.width, bitmap.height)
            val scaled = if (w != bitmap.width || h != bitmap.height) Bitmap.createScaledBitmap(bitmap, w, h, true) else bitmap
            val jpeg = ByteArrayOutputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                out.toByteArray()
            }
            if (scaled !== bitmap) scaled.recycle()
            photos.add(Photo(jpeg, source ?: Uri.EMPTY))
            _count.value = photos.size
            AppLogger.i(TAG, "picture attached (${jpeg.size / 1024} KB), ${photos.size} pending")
            true
        } catch (e: Throwable) {
            AppLogger.w(TAG, "could not attach picture: ${e.javaClass.simpleName}")
            false
        }
    }

    /** Pictures waiting now. */
    @get:Synchronized val pending: Int get() = photos.size

    @Synchronized
    fun take(): List<Photo> {
        val out = photos.toList()
        photos.clear()
        _count.value = 0
        return out
    }

    @Synchronized
    fun clear() {
        photos.clear()
        _count.value = 0
    }

    /**
     * A URI the chat can open later. The app's own camera shots stay in the gallery and are
     * linked there; a picked or shared photo's URI only lasts while its grant does, so the
     * downscaled copy is kept in app storage instead.
     */
    fun keep(context: Context, photo: Photo): String {
        if (photo.source.authority == android.provider.MediaStore.AUTHORITY) {
            val own = try {
                context.contentResolver.query(photo.source, arrayOf(android.provider.MediaStore.MediaColumns.OWNER_PACKAGE_NAME), null, null, null)
                    ?.use { c -> c.moveToFirst() && c.getString(0) == context.packageName } ?: false
            } catch (_: Exception) { false }
            if (own) return photo.source.toString()
        }
        return try {
            val dir = java.io.File(context.filesDir, "chat_photos").apply { mkdirs() }
            val f = java.io.File(dir, "photo_${System.currentTimeMillis()}_${(Math.random() * 1e6).toInt()}.jpg")
            f.writeBytes(photo.jpeg)
            androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", f).toString()
        } catch (e: Exception) {
            AppLogger.w(TAG, "could not keep photo for chat: ${e.message}")
            ""
        }
    }

    /** Visual tokens the assistant counts for an image this size: one per started 28x28 patch. */
    fun visualTokens(width: Int, height: Int): Int = ((width + PATCH - 1) / PATCH) * ((height + PATCH - 1) / PATCH)

    /**
     * Scale so the long side is at most [max] and the image costs at most [maxTokens] visual
     * tokens; never upscale. Pure, for tests.
     */
    fun targetSize(width: Int, height: Int, max: Int = MAX_LONG_SIDE, maxTokens: Int = MAX_VISUAL_TOKENS): Pair<Int, Int> {
        val long = maxOf(width, height)
        if (long <= 0) return width to height
        var scale = minOf(1.0, max.toDouble() / long, Math.sqrt(maxTokens.toDouble() * PATCH * PATCH / (width.toDouble() * height)))
        fun dims(s: Double) = maxOf(1, (width * s).toInt()) to maxOf(1, (height * s).toInt())
        // Rounding up to whole patches can tip the area estimate a few tokens over the cap.
        while (scale < 1.0 || visualTokens(width, height) > maxTokens) {
            val (w, h) = dims(scale)
            if (visualTokens(w, h) <= maxTokens) return w to h
            scale *= 0.99
        }
        return width to height
    }

    /**
     * At the larger size a 12 MP photo decodes at full resolution (about 48 MB as a bitmap),
     * so running out of memory is caught and the decode retried at half resolution.
     */
    private fun encode(context: Context, uri: Uri, minSample: Int = 1): ByteArray? { return try {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        // Decode at the smallest power-of-two step that still covers the target, then scale.
        val target = maxOf(targetSize(bounds.outWidth, bounds.outHeight).let { maxOf(it.first, it.second) }, 1)
        var sample = minSample
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= target) sample *= 2
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val rotation = resolver.openInputStream(uri)?.use {
            when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f
        val (w, h) = targetSize(decoded.width, decoded.height)
        var bmp = if (w != decoded.width) Bitmap.createScaledBitmap(decoded, w, h, true).also { decoded.recycle() } else decoded
        if (rotation != 0f) {
            val turned = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rotation) }, true)
            if (turned !== bmp) bmp.recycle()
            bmp = turned
        }
        ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            out.toByteArray()
        }
    } catch (e: OutOfMemoryError) {
        if (minSample >= 8) { AppLogger.e(TAG, "out of memory reading photo $uri"); null }
        else { AppLogger.w(TAG, "out of memory reading photo, retrying at 1/${minSample * 2}"); encode(context, uri, minSample * 2) }
    } catch (e: Exception) {
        AppLogger.e(TAG, "could not read photo $uri", e)
        null
    } }
}

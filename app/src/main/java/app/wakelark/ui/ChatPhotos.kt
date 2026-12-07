package app.wakelark.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import app.wakelark.util.AppLogger
import java.util.concurrent.Executors

/**
 * Thumbnails for photos sent in chat. Decoded off the main thread and cached; a tap opens
 * the photo in the phone's viewer. A photo deleted from the gallery shows as a grey tile.
 */
object ChatPhotos {
    private const val TAG = "ChatPhotos"
    private const val SIZE_DP = 120
    // Sized in kilobytes of bitmap, not by count (ThumbBudget).
    private val cache = object : LruCache<String, Bitmap>(ThumbBudget.cacheKb(Runtime.getRuntime().maxMemory())) {
        override fun sizeOf(key: String, value: Bitmap): Int = ThumbBudget.sizeKb(value.byteCount)
    }
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun bind(row: LinearLayout, images: List<String>) {
        row.removeAllViews()
        row.visibility = if (images.isEmpty()) View.GONE else View.VISIBLE
        val ctx = row.context
        val px = (SIZE_DP * ctx.resources.displayMetrics.density).toInt()
        val gap = (4 * ctx.resources.displayMetrics.density).toInt()
        for (s in images) {
            val iv = ImageView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(px, px).apply { marginStart = gap }
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(0x22888888)
                contentDescription = "Photo sent"
                tag = s
                setOnClickListener { open(it, s) }
            }
            row.addView(iv)
            val hit = cache.get(s)
            if (hit != null) { iv.setImageBitmap(hit); continue }
            worker.execute {
                val bmp = try {
                    val uri = Uri.parse(s)
                    if (android.os.Build.VERSION.SDK_INT >= 29) ctx.contentResolver.loadThumbnail(uri, Size(px, px), null)
                    else ctx.contentResolver.openInputStream(uri)?.use {
                        android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = 8 })
                    }
                } catch (e: Exception) {
                    AppLogger.w(TAG, "no thumbnail for a chat photo: ${e.message}")
                    null
                }
                if (bmp != null) cache.put(s, bmp)
                main.post { if (iv.tag == s && bmp != null) iv.setImageBitmap(bmp) }
            }
        }
    }

    /** A render on the server (`GET /v1/image?path=`, or an http(s) URL), decoded off the main thread into [iv] and cached like the thumbnails. */
    fun bindRemote(iv: ImageView, image: String) {
        iv.tag = image
        iv.setImageDrawable(null)
        cache.get(image)?.let { iv.setImageBitmap(it); return }
        val ctx = iv.context.applicationContext
        worker.execute {
            val bmp = try {
                val s = app.wakelark.settings.SettingsManager.getInstance(ctx)
                val req = if (ModelTag.isUrl(image)) okhttp3.Request.Builder().url(image)
                else app.wakelark.alerts.AlertCenter.builder(s, "/v1/image?path=${java.net.URLEncoder.encode(image, "UTF-8")}")
                http.newCall(req.build()).execute().use { r ->
                    if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
                    android.graphics.BitmapFactory.decodeStream(r.body?.byteStream())
                }
            } catch (e: Exception) {
                AppLogger.w(TAG, "no render for a part card: ${e.javaClass.simpleName} ${e.message?.take(80)}")
                null
            }
            if (bmp != null) cache.put(image, bmp)
            main.post { if (iv.tag == image && bmp != null) iv.setImageBitmap(bmp) }
        }
    }

    private val http by lazy { okhttp3.OkHttpClient.Builder().connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS).readTimeout(30, java.util.concurrent.TimeUnit.SECONDS).build() }

    private fun open(v: View, s: String) {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(s), "image/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try { v.context.startActivity(i) } catch (_: ActivityNotFoundException) {
            Toast.makeText(v.context, "No app to open the photo", Toast.LENGTH_SHORT).show()
        } catch (e: SecurityException) {
            Toast.makeText(v.context, "That photo is no longer available", Toast.LENGTH_SHORT).show()
        }
    }
}

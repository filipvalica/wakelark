package app.wakelark.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.appcompat.app.AppCompatActivity
import app.wakelark.R
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * The 3D model viewer (requests 387 and 388, decided 2026-11-19): the bridge starts the CAD viewer on demand and hands over its
 * URL, and the phone shows it in [ModelViewerActivity]. Two ways in, both carrying the URL the server chose:
 *   `[[do: show model <url>]]` in a reply (the assistant's own directive, after "show the model"), and
 *   `[[part: <image> | <url>]]` in a reply: a /part approval card in the chat, the render with a View 3D button.
 * Pure here so the parsing has tests.
 */
object ModelTag {
    private val PART = Regex("\\[\\[\\s*part:\\s*([^\\]]+?)\\s*\\]\\]", RegexOption.IGNORE_CASE)
    // The server prompt's own tags (bridge.cad_rules): `[[image: <png path>]]` and `[[model: <stl path>]]`, paths under its CAD folder.
    private val IMAGE = Regex("\\[\\[\\s*image:\\s*([^\\]]+?)\\s*\\]\\]", RegexOption.IGNORE_CASE)
    private val MODEL = Regex("\\[\\[\\s*model:\\s*([^\\]]+?)\\s*\\]\\]", RegexOption.IGNORE_CASE)
    private val SHOW = Regex("^show (?:the )?model (https?://\\S+)$", RegexOption.IGNORE_CASE)

    /** A part card: [image] is a path on the server (`GET /v1/image?path=`) or an http(s) URL; [url] opens the viewer, or null. */
    data class Card(val image: String, val url: String?)

    /** The model path of a `[[model: ...]]` tag, a path on the server that [open] turns into a viewer URL. */
    fun modelPath(text: String): String? = MODEL.find(text)?.groupValues?.get(1)?.takeIf { it.isNotEmpty() }

    fun cards(text: String): List<Card> {
        val parts = PART.findAll(text).mapNotNull { m ->
            val (img, url) = m.groupValues[1].split("|", limit = 2).map { it.trim() }.let { it[0] to it.getOrNull(1) }
            if (img.isEmpty()) null else Card(img, url?.takeIf { isUrl(it) })
        }
        val model = modelPath(text)
        return (parts + IMAGE.findAll(text).map { Card(it.groupValues[1], model) }).distinct().toList()
    }

    fun strip(text: String): String = text.replace(PART, "").replace(IMAGE, "").replace(MODEL, "").replace(Regex("\n{3,}"), "\n\n").trim()

    /** The URL in "show model <url>" (the directive text), or null. */
    fun showUrl(phrase: String): String? = SHOW.matchEntire(phrase.trim())?.groupValues?.get(1)

    fun isUrl(s: String) = s.startsWith("http://", true) || s.startsWith("https://", true)

    /** Opens the viewer on [url], or on a server model path: POST /v1/viewer starts the viewer and returns the page's URL. */
    fun open(c: Context, url: String) {
        if (isUrl(url)) return show(c, url)
        val ctx = c.applicationContext
        Thread {
            try {
                val s = app.wakelark.settings.SettingsManager.getInstance(ctx)
                val body = org.json.JSONObject().put("path", url).toString().toRequestBody("application/json".toMediaType())
                val req = app.wakelark.alerts.AlertCenter.builder(s, "/v1/viewer").post(body).build()
                val page = okhttp3.OkHttpClient.Builder().callTimeout(100, java.util.concurrent.TimeUnit.SECONDS).build().newCall(req).execute().use { r ->
                    if (!r.isSuccessful) null else org.json.JSONObject(r.body?.string().orEmpty()).optString("url").takeIf { isUrl(it) }
                }
                if (page != null) show(ctx, page) else app.wakelark.util.AppLogger.w("ModelTag", "the viewer gave no page")
            } catch (e: Exception) { app.wakelark.util.AppLogger.w("ModelTag", "could not start the viewer: ${e.javaClass.simpleName}") }
        }.start()
    }

    private fun show(c: Context, url: String) {
        c.startActivity(Intent(c, ModelViewerActivity::class.java).putExtra(ModelViewerActivity.EXTRA_URL, url)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }
}

/** A WebView on the CAD viewer page (three.js): one finger orbits, two pinch and pan. Only http(s) pages, and only the server's own host. */
class ModelViewerActivity : AppCompatActivity() {
    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")  // the viewer is a three.js page served by the user's own bridge
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.model_viewer_title)
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            // Touch orbit, pinch zoom and pan belong to the page: do not let the screen scroll steal the drag.
            setOnTouchListener { v, _ -> v.parent?.requestDisallowInterceptTouchEvent(true); false }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: android.webkit.WebResourceRequest) = !sameHost(r.url)
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(v: WebView, p: Int) { bar.progress = p; bar.visibility = if (p >= 100) android.view.View.GONE else android.view.View.VISIBLE }
            }
        }
        setContentView(FrameLayout(this).apply {
            addView(web, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (4 * resources.displayMetrics.density).toInt()))
        })
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        load(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        load(intent)
    }

    private var host: String? = null

    private fun load(i: Intent) {
        val url = i.getStringExtra(EXTRA_URL)?.takeIf { ModelTag.isUrl(it) }
        if (url == null) { finish(); return }
        host = Uri.parse(url).host
        web.loadUrl(url)
    }

    private fun sameHost(u: Uri) = u.host == host

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    companion object { const val EXTRA_URL = "url" }
}

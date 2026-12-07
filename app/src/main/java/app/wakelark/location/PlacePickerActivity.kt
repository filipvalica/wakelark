package app.wakelark.location

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import app.wakelark.R
import app.wakelark.settings.SettingsManager

/**
 * Picks the fixed place on a map: a page in assets/picker (Leaflet over OpenStreetMap tiles, a search
 * box that uses the Open-Meteo geocoder) with one bridge call, [Bridge.save]. The choice is written to
 * settings and the screen closes; choosing a place also switches the Location setting to "Fixed place".
 * Needs the internet for tiles; no account and no key.
 */
class PlacePickerActivity : AppCompatActivity() {
    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.picker_title)
        web = WebView(this)
        setContentView(web)
        val s = web.settings
        s.javaScriptEnabled = true
        s.allowFileAccess = false           // assets (file:///android_asset) load regardless; no other file is readable
        s.allowContentAccess = false
        @Suppress("DEPRECATION") run { s.allowFileAccessFromFileURLs = false; s.allowUniversalAccessFromFileURLs = false }
        s.userAgentString = s.userAgentString + " Wakelark"
        web.addJavascriptInterface(Bridge(), "Android")
        // Saved place, else where the phone is now, else the middle of the map: never 0,0 (PickerStart).
        val fix = lastKnownFix()
        val start = PickerStart.of(SettingsManager.getInstance(this).getFixedPlace(), fix?.latitude, fix?.longitude)
        web.loadUrl("file:///android_asset/picker/place_picker.html${start.query()}")
    }

    /** The newest fix any provider already has; no new request is made and nothing is asked of the user. */
    @SuppressLint("MissingPermission")
    private fun lastKnownFix(): android.location.Location? = try {
        if (!app.wakelark.parking.ParkingManager.hasPermission(this)) null
        else getSystemService(android.location.LocationManager::class.java)
            ?.let { lm -> lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time } }
    } catch (_: Exception) { null }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    private inner class Bridge {
        @JavascriptInterface
        fun save(lat: Double, lon: Double, label: String) {
            val place = FixedPlace.of(lat, lon, label) ?: return
            runOnUiThread {
                val sm = SettingsManager.getInstance(this@PlacePickerActivity)
                sm.setFixedPlace(place)
                sm.setLocationMode(LocationMode.FIXED)
                finish()
            }
        }

        @JavascriptInterface
        fun notFoundText(): String = getString(R.string.picker_not_found)

        /** Search with the phone's geocoder (zip codes land on the zip, not the city centre); answers via onFound(id, json). */
        @JavascriptInterface
        fun find(id: Int, query: String) = geocode(id, "onFound") {
            it.getFromLocationName(query, 1)?.firstOrNull()?.let { a ->
                Triple(a.latitude, a.longitude, PlaceLabel.of(a.subLocality, a.locality, a.subAdminArea, a.adminArea, a.postalCode, query))
            }
        }

        /** The name of a tapped point; answers via onNamed(id, json). */
        @JavascriptInterface
        fun nameAt(id: Int, lat: Double, lon: Double) = geocode(id, "onNamed") {
            it.getFromLocation(lat, lon, 1)?.firstOrNull()?.let { a ->
                Triple(lat, lon, PlaceLabel.of(a.subLocality, a.locality, a.subAdminArea, a.adminArea, a.postalCode))
            }
        }
    }

    /** Runs a geocoder call off the main thread and hands the page {lat, lon, label}, or null to use its fallback. */
    private fun geocode(id: Int, callback: String, call: (android.location.Geocoder) -> Triple<Double, Double, String>?) {
        Thread {
            val r = try {
                if (android.location.Geocoder.isPresent()) @Suppress("DEPRECATION") call(android.location.Geocoder(this, java.util.Locale.getDefault())) else null
            } catch (_: Exception) { null }
            val json = r?.let { org.json.JSONObject().put("lat", it.first).put("lon", it.second).put("label", it.third).toString() } ?: "null"
            runOnUiThread { if (!isFinishing && !isDestroyed) web.evaluateJavascript("$callback($id, $json)", null) }
        }.start()
    }
}

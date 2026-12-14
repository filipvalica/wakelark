package app.wakelark.diag

import app.wakelark.util.AppLogger
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/**
 * Real-voice wake audio, opt-in (Settings, "Save wake audio for tuning"). The wake listener
 * keeps the last [KwsWakeClipBuffer.SECONDS] seconds of microphone audio; each detection
 * posts that window to the server (POST /v1/wakeclip, raw 16 kHz 16-bit mono), which files
 * it for the wake bench and for training a purpose-built wake model. A retry after a miss
 * lands in the same window as the wake that worked, so misses are captured too. Nothing is
 * kept on the phone. The clips are what was said near the phone, which is why it is off by
 * default.
 */
object WakeClips {
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    /** Mirrors SettingsManager.isWakeClips(); set at startup and when the switch changes. */
    @Volatile var enabled = false
    @Volatile var baseUrl = ""
    /** The API token from Settings; a server that requires one refuses a clip without it. */
    @Volatile var token = ""

    /** Connected Bluetooth or wired outputs (earbuds, car), for sorting clips by setup later. */
    fun outputs(context: android.content.Context): String {
        val am = context.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        return am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.type in setOf(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                android.media.AudioDeviceInfo.TYPE_BLE_HEADSET, android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_USB_HEADSET) }
            .map { it.productName.toString() }.distinct().joinToString("+").ifEmpty { "none" }
    }

    /**
     * [rigTest]: a test-mode clip the rig asked for (reply-clips-on); it goes even with "Save wake audio" off, but only
     * while test mode is still on, since the bridge keeps it out of the real clips by the run header alone.
     */
    fun post(pcm: ShortArray, kind: String, meta: String, rigTest: Boolean = false) {
        val url = baseUrl
        // Read once: the header below must carry the same run this check saw. A rig clip with no run is dropped,
        // even with "Save wake audio" on, so it can never be filed with the real voices.
        val run = app.wakelark.testmode.TestMode.runId()
        if (rigTest && run == null) return
        if (!(enabled || rigTest) || url.isBlank() || pcm.isEmpty()) return
        val bytes = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { asShortBuffer().put(pcm) }.array()
        val request = Request.Builder()
            .url("${url.trimEnd('/')}/v1/wakeclip")
            .header("x-clip-kind", kind)
            .header("x-clip-ts", System.currentTimeMillis().toString())
            .header("x-clip-meta", meta.replace(Regex("[^\\x20-\\x7e]"), "?").take(300))  // headers must be ASCII
            .post(bytes.toRequestBody("application/octet-stream".toMediaType()))
            .also { val t = token; if (t.isNotBlank()) it.addHeader("Authorization", "Bearer $t") }
            .also { b -> run?.let { b.header(app.wakelark.testmode.TestModeHeader.HEADER, it); AppLogger.i("WakeClips", "clip labelled test run=$it") } }
            .build()
        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { AppLogger.w("WakeClips", "clip upload failed: ${e.message}") }
            override fun onResponse(call: Call, response: Response) { response.use { if (it.isSuccessful) AppLogger.d("WakeClips", "clip uploaded ($kind, ${pcm.size / 16} ms)") else AppLogger.w("WakeClips", "clip refused: HTTP ${it.code} ($kind)") } }
        })
    }
}

/** A ring of the last [seconds] seconds of 16 kHz mic audio, as heard before any gain or filter. */
class KwsWakeClipBuffer(seconds: Int = SECONDS) {
    companion object { const val SECONDS = 12 }
    private val ring = ShortArray(16_000 * seconds)
    private var pos = 0
    private var filled = false

    // Written by the wake loop, read by the missed-wake button on the main thread.
    @Synchronized fun add(pcm: ShortArray, n: Int) {
        for (i in 0 until n) {
            ring[pos] = pcm[i]
            if (++pos == ring.size) { pos = 0; filled = true }
        }
    }

    /** Empties the ring, so the next snapshot holds only what came after. */
    @Synchronized fun clear() { pos = 0; filled = false }

    /** Oldest first. */
    @Synchronized fun snapshot(): ShortArray =
        if (!filled) ring.copyOf(pos) else ShortArray(ring.size) { ring[(pos + it) % ring.size] }
}

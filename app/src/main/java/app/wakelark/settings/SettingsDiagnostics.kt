package app.wakelark.settings

import okhttp3.*
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import app.wakelark.api.AssistantApiClient
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.core.content.ContextCompat
import android.content.res.ColorStateList
import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import app.wakelark.R
import app.wakelark.service.VoiceService
import app.wakelark.stt.AndroidSttEngine
import app.wakelark.tts.AndroidTtsEngine
import app.wakelark.util.AppLogger
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import java.io.File
import java.util.*

private const val WAKE_TEST_MS = app.wakelark.wakeword.WakeTest.DURATION_MS

/**
 * The Diagnostics page's test bench: voice, microphone, speech recognition, wake word and API probe,
 * plus the log copy, export and clear buttons. Each test runs its own engine or client, so the engines
 * live here and [release] stops them when the screen closes. The views and [SettingsManager] belong to
 * the activity; each test body runs with the activity as receiver.
 *
 * Order in this file: testTts, testMic, testSttRecognition, testWakeWord with finishWakeTest, probeApi,
 * then the log buttons (copyLogs, exportLogsToFile, clearLogs) and release.
 */
internal class SettingsDiagnostics(private val activity: SettingsActivity) {
    private var wakeWordTestEngine: app.wakelark.wakeword.WakeWordEngine? = null
    // A mic test and an API probe still running when the screen closes are stopped in release().
    private var micTestStop: java.util.concurrent.atomic.AtomicBoolean? = null
    private var probeSource: EventSource? = null
    private var wakeTestHits = 0
    private var sttDiagnosticEngine: AndroidSttEngine? = null
    private var sttDiagnosticStateJob: Job? = null
    private var sttDiagnosticStartedAtMs: Long = 0L
    private var sttDiagnosticCompleted = false

    fun testTts() {
        with(activity) {
            btnTestTts.isEnabled = false
            tvTtsResult.text = "Testing voice..."
            AppLogger.i("SettingsActivity", "Settings TTS test requested")
            try {
                val tts = settingsTts
                if (tts == null) {
                    tvTtsResult.text = "Voice: still starting"
                    lastTtsTestStatus = "Init pending"
                    AppLogger.w("SettingsActivity", "Settings TTS test aborted: TTS still initializing")
                    refreshTtsDiagnostics()
                    btnTestTts.isEnabled = true
                    return
                }
                val selectedVoice = availableVoices.firstOrNull {
                    app.wakelark.tts.AndroidTtsEngine.displayVoiceName(it) == settingsManager!!.getTtsVoiceName()
                }
                tts.setSpeechRate(sliderTtsRate.value)
                tts.setPitch(sliderTtsPitch.value)
                if (selectedVoice != null) {
                    tts.voice = selectedVoice
                    AppLogger.i("SettingsActivity", "Settings TTS test voice=${selectedVoice.name}")
                }
                val result = tts.speak("${AssistantName.current} voice test", TextToSpeech.QUEUE_FLUSH, null, "settings_test")
                AppLogger.i("SettingsActivity", "Settings TTS speak() result=$result defaultEngine=${tts.defaultEngine}")
                lastTtsTestStatus = "Requested (result=$result)"
                refreshTtsDiagnostics()
                tvTtsResult.text = "Voice: requested (result=$result)"
                logHandler.postDelayed({
                    if (!btnTestTts.isEnabled) {
                        btnTestTts.isEnabled = true
                        if (lastTtsTestStatus == "Requested (result=$result)") {
                            lastTtsTestStatus = "No completion callback observed"
                            AppLogger.w("SettingsActivity", "Settings TTS test timed out waiting for completion callback")
                            refreshTtsDiagnostics()
                            tvTtsResult.text = "Voice: no completion callback observed"
                        }
                    }
                }, 6000)
            } catch (e: Exception) {
                tvTtsResult.text = "Voice error: ${e.message}"
                lastTtsTestStatus = "Exception: ${e.message}"
                AppLogger.e("SettingsActivity", "Settings TTS test exception", e)
                refreshTtsDiagnostics()
                btnTestTts.isEnabled = true
            }
        }
    }

    fun testMic() {
        with(activity) {
            btnTestMic.isEnabled = false
            tvSttResult.text = "Listening... speak now"
            val handler = Handler(Looper.getMainLooper())
            val stopFlag = java.util.concurrent.atomic.AtomicBoolean(false)
            micTestStop = stopFlag

            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
                tvSttResult.text = "Microphone error: not allowed"
                btnTestMic.isEnabled = true
                return
            }

            try {
                val sampleRate = 16000
                val frameSize = 1280  // 80ms at 16kHz
                val minBuf = AudioRecord.getMinBufferSize(
                    sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val bufSize = maxOf(minBuf, frameSize * 2)

                val audioRecord = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize
                )

                if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                    tvSttResult.text = "Mic error: AudioRecord failed to init"
                    btnTestMic.isEnabled = true
                    return
                }

                audioRecord.startRecording()
                val gain = deviceMicGain
                // read() blocks for each 80 ms frame, so it runs off the main thread; only the level is posted back.
                Thread({
                    val buffer = ShortArray(frameSize)
                    var error: String? = null
                    try {
                        while (!stopFlag.get()) {
                            val read = audioRecord.read(buffer, 0, frameSize)
                            if (read < 0) { AppLogger.w("SettingsActivity", "Mic test read error $read"); error = "read error $read"; break }
                            if (read == 0) continue
                            var sum = 0.0
                            for (i in 0 until read) sum += (buffer[i] * buffer[i]).toDouble()
                            val level = computeMeterLevel(kotlin.math.sqrt(sum / read), gain)
                            handler.post {
                                if (stopFlag.get()) return@post
                                micMeter.progress = level
                                tvSttResult.text = "Level: $level%, speak into the mic"
                            }
                        }
                    } catch (e: Exception) {
                        AppLogger.e("SettingsActivity", "Mic test failed", e)
                        error = e.message ?: e.javaClass.simpleName
                    } finally {
                        try { audioRecord.stop() } catch (e: IllegalStateException) { AppLogger.w("SettingsActivity", "Mic test stop: ${e.message}") }
                        audioRecord.release()
                        // The button comes back only once the mic is released, and an error is not overwritten by "complete".
                        val err = error
                        handler.post {
                            tvSttResult.text = if (err != null) "Mic error: $err" else "Mic test complete. The bar should have moved."
                            btnTestMic.isEnabled = true
                        }
                    }
                }, "settings-mic-test").start()

                // Stop after 8 seconds
                handler.postDelayed({ stopFlag.set(true) }, 8000)

            } catch (e: Exception) {
                tvSttResult.text = "Mic error: ${e.message}"
                btnTestMic.isEnabled = true
            }
        }
    }

    fun testSttRecognition() {
        with(activity) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
                tvSttDiagResult.text = "Recognition error: microphone not allowed"
                return
            }

            cleanupSttDiagnosticEngine()

            btnTestSttRecognition.isEnabled = false
            sttDiagnosticStartedAtMs = System.currentTimeMillis()
            sttDiagnosticCompleted = false
            tvSttDiagResult.text = "Recognition: initializing..."

            val engine = AndroidSttEngine(this, recognizerOwner = "settings_stt_diag").apply {
                setSilenceTimeout(settingsManager!!.getSilenceTimeout())
                onPartialText = { partial ->
                    runOnUiThread {
                        if (!sttDiagnosticCompleted) {
                            val elapsed = formatSttDiagElapsed()
                            tvSttDiagResult.text = "Recognition: partial \"$partial\" (${elapsed})"
                        }
                    }
                }
                onTextResult = { text ->
                    runOnUiThread {
                        sttDiagnosticCompleted = true
                        val elapsed = formatSttDiagElapsed()
                        tvSttDiagResult.text = if (text.isBlank()) {
                            "Recognition: blank/no-match fallback (${elapsed})"
                        } else {
                            "Recognition: final \"$text\" (${elapsed})"
                        }
                        btnTestSttRecognition.isEnabled = true
                    }
                    cleanupSttDiagnosticEngine()
                }
            }
            sttDiagnosticEngine = engine
            engine.init()

            sttDiagnosticStateJob = lifecycleScope.launch {
                engine.state.collectLatest { state ->
                    if (sttDiagnosticCompleted) return@collectLatest
                    val elapsed = formatSttDiagElapsed()
                    runOnUiThread {
                        when (state) {
                            AndroidSttEngine.State.Idle -> tvSttDiagResult.text = "Recognition: idle (${elapsed})"
                            AndroidSttEngine.State.Loading -> tvSttDiagResult.text = "Recognition: loading (${elapsed})"
                            AndroidSttEngine.State.Ready -> tvSttDiagResult.text = "Recognition: ready, speak now (${elapsed})"
                            AndroidSttEngine.State.Listening -> tvSttDiagResult.text = "Recognition: listening (${elapsed})"
                            is AndroidSttEngine.State.Error -> {
                                sttDiagnosticCompleted = true
                                tvSttDiagResult.text = "Recognition: error ${state.msg} (${elapsed})"
                                btnTestSttRecognition.isEnabled = true
                                cleanupSttDiagnosticEngine()
                            }
                        }
                    }
                }
            }

            AppLogger.i("SettingsActivity", "Settings STT diagnostic requested")
            engine.startListening()
        }
    }

    private fun cleanupSttDiagnosticEngine() {
        sttDiagnosticStateJob?.cancel()
        sttDiagnosticStateJob = null
        sttDiagnosticEngine?.shutdown()
        sttDiagnosticEngine = null
    }

    private fun formatSttDiagElapsed(): String {
        val elapsedMs = (System.currentTimeMillis() - sttDiagnosticStartedAtMs).coerceAtLeast(0L)
        return String.format(Locale.US, "%.1fs", elapsedMs / 1000f)
    }

    /**
     * Twenty seconds of saying the wake phrase, counting how many tries it catches. The
     * service's own wake listener is paused meanwhile: with both listening, one wake
     * started a conversation and the other fired again in the middle of it (2026-10-25
     * 22:59:49 and :53).
     */
    fun testWakeWord() {
        with(activity) {
            btnTestWw.isEnabled = false
            levelMeter.progress = 0
            val typedPhrase = inputWakePhrase.text?.toString()?.trim().orEmpty().ifBlank { settingsManager!!.getWakePhrase() }
            // A name typed but not saved yet is what the user wants to try.
            val typedName = AssistantName.clean(inputAssistantName.text?.toString().orEmpty())
            val wakePhrase = typedName?.let { AssistantName.phraseAfterRename(typedPhrase, settingsManager!!.getAssistantName(), it) } ?: typedPhrase
            val testName = typedName ?: settingsManager!!.getAssistantName()
            wakeWordTestEngine?.release()
            wakeTestHits = 0
            tvWwResult.text = "Say '$wakePhrase' a few times, pausing between tries (${WAKE_TEST_MS / 1000} s)"
            sendToVoiceService(app.wakelark.service.VoiceService.ACTION_PAUSE_MANUAL_MIC)
            val meter: (Float) -> Unit = { rmsdB -> runOnUiThread { levelMeter.progress = app.wakelark.wakeword.WakeTest.meterLevel(rmsdB) } }
            // Test the listener the service will use.
            val engine = app.wakelark.wakeword.WakeTest.engine(this, switchWakeOnDevice.isChecked, wakePhrase, testName,
                sliderSensitivity.value, deviceMicGain, wakeFilterForTest(), settingsManager!!.getWakeWordModel(), meter)
            wakeWordTestEngine = engine

            fun listen() {
                engine.startListening(
                    onWakeWordDetected = {
                        runOnUiThread {
                            if (wakeWordTestEngine !== engine) return@runOnUiThread
                            wakeTestHits++
                            tvWwResult.text = "Caught $wakeTestHits ✓ Say it again"
                            AppLogger.i("SettingsActivity", "Wake test: caught $wakeTestHits")
                            listen()
                        }
                    },
                    onError = { err ->
                        runOnUiThread {
                            if (wakeWordTestEngine !== engine) return@runOnUiThread
                            tvWwResult.text = "Wake word error: $err"
                            finishWakeTest()
                        }
                    }
                )
            }
            listen()

            lifecycleScope.launch {
                kotlinx.coroutines.delay(WAKE_TEST_MS)
                if (wakeWordTestEngine !== engine) return@launch
                val n = wakeTestHits
                tvWwResult.text = if (n == 0) "No detection in ${WAKE_TEST_MS / 1000} seconds"
                    else "Caught $n ${if (n == 1) "time" else "times"} in ${WAKE_TEST_MS / 1000} seconds. Compare with how many times you said it."
                AppLogger.i("SettingsActivity", "Wake test finished: caught $n in ${WAKE_TEST_MS / 1000}s (sensitivity ${"%.2f".format(sliderSensitivity.value)}, gain ${"%.1f".format(deviceMicGain)})")
                finishWakeTest()
            }
        }
    }

    /** The test hears the filter as the service will start it: On/Off as set, Auto from the current audio route. */
    private fun wakeFilterForTest(): Boolean = app.wakelark.audio.WakeFilterPolicy.resolve(
        DeviceStore.current(activity, activity.settingsManager!!).filter, app.wakelark.audio.AudioRouteProbe.current(activity))

    fun finishWakeTest() {
        with(activity) {
            levelMeter.progress = 0
            btnTestWw.isEnabled = true
            wakeWordTestEngine?.release()
            wakeWordTestEngine = null
            sendToVoiceService(app.wakelark.service.VoiceService.ACTION_RESUME_MANUAL_MIC)
        }
    }

    private fun computeMeterLevel(rms: Double, gain: Float): Int {
        val amplified = (rms * gain).coerceAtLeast(1.0)
        val normalized = (amplified / Short.MAX_VALUE).coerceIn(1e-6, 1.0)
        val db = 20.0 * kotlin.math.log10(normalized)
        return (((db + 50.0) / 50.0) * 100.0).toInt().coerceIn(0, 100)
    }

    /** Fires a real /v1/responses streaming probe and logs every SSE event to the in-app log buffer.
     *  This is the primary diagnostic for the "the assistant types but no output" issue. */
    fun probeApi() {
        with(activity) {
            // Capture button reference to avoid stale references across async callbacks
            val btn = btnTestApi
            val greenColor = ContextCompat.getColor(this, R.color.api_ok_green)
            val redColor = ContextCompat.getColor(this, R.color.api_failed_red)

            // Enter loading state
            btn.isEnabled = false
            btn.text = getString(R.string.btn_testing_api)
            btn.backgroundTintList = null
            tvDiagServer.text = "Probe: Sending test request..."
            AppLogger.i("SettingsActivity", "=== API PROBE START ===")

            val baseUrl = settingsManager!!.getServerUrl()
            val token = settingsManager!!.getApiToken()

            if (baseUrl.isBlank()) {
                tvDiagServer.text = "Probe: server address not set"
                AppLogger.e("SettingsActivity", "Probe aborted: server address blank")
                btn.isEnabled = true
                btn.text = getString(R.string.btn_test_api)
                btn.backgroundTintList = null
                return
            }

            val probeUrl = "${baseUrl.trimEnd('/')}/v1/responses"
            AppLogger.i("SettingsActivity", "Probe URL: $probeUrl")

            val jsonBody = org.json.JSONObject().apply {
                put("model", app.wakelark.api.AssistantApiClient.DEFAULT_MODEL)
                put("input", "hello")
                put("stream", true)
            }.toString()

            val request = Request.Builder()
                .url(probeUrl)
                .also { if (token.isNotBlank()) it.addHeader("Authorization", "Bearer $token") }
                .addHeader("Accept", "text/event-stream")
                .addHeader("Content-Type", "application/json")
                .post(jsonBody.toRequestBody("application/json".toMediaType()))
                .build()

            val probeClient = OkHttpClient.Builder()
                .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .build()

            val listener = object : EventSourceListener() {
                override fun onOpen(eventSource: EventSource, response: Response) {
                    AppLogger.i("SettingsActivity", "Probe: SSE opened (${response.code})")
                    runOnUiThread { tvDiagServer.text = "Probe: Connected, receiving..." }
                }

                override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                    AppLogger.i("SettingsActivity", "Probe EVENT[type=$type] data=${data.take(100)}")
                }

                override fun onClosed(eventSource: EventSource) {
                    AppLogger.i("SettingsActivity", "Probe: SSE closed === END ===")
                    runOnUiThread {
                        tvDiagServer.text = "Probe: complete. Check the log below."
                        btn.isEnabled = true
                        btn.text = getString(R.string.btn_api_ok)
                        btn.backgroundTintList = ColorStateList.valueOf(greenColor)
                    }
                }

                override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                    val code = response?.code ?: 0
                    val msg = "Probe FAILED: HTTP $code, ${t?.message ?: response?.message}"
                    AppLogger.e("SettingsActivity", msg)
                    runOnUiThread {
                        tvDiagServer.text = "Probe failed: HTTP $code"
                        btn.isEnabled = true
                        btn.text = getString(R.string.btn_api_failed)
                        btn.backgroundTintList = ColorStateList.valueOf(redColor)
                    }
                }
            }

            try {
                probeSource = EventSources.createFactory(probeClient)
                    .newEventSource(request, listener)
                AppLogger.i("SettingsActivity", "Probe: EventSource created, waiting for response...")
            } catch (e: Exception) {
                AppLogger.e("SettingsActivity", "Probe: Exception creating EventSource", e)
                tvDiagServer.text = "Probe failed: ${e.message}"
                btn.isEnabled = true
                btn.text = getString(R.string.btn_api_failed)
                btn.backgroundTintList = ColorStateList.valueOf(redColor)
            }
        }
    }

    fun copyLogs() {
        with(activity) {
            val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = android.content.ClipData.newPlainText("${getString(R.string.app_name)} logs", tvLogBuffer.text)
            clipboard.setPrimaryClip(clip)
            Toast.makeText(this, "Logs copied to clipboard", Toast.LENGTH_SHORT).show()
        }
    }

    /** Export logs to a file in the app's external files folder (a local file; the server-side copy is the diagnostics upload). */
    fun exportLogsToFile() {
        with(activity) {
            try {
                val fileName = "wakelark_logs_${System.currentTimeMillis()}.txt"
                val file = File(getExternalFilesDir(null), fileName)
                file.writeText(AppLogger.getLogBuffer())
                Toast.makeText(this, "Logs exported to ${file.absolutePath}", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                AppLogger.e("SettingsActivity", "File export failed: ${e.message}")
                Toast.makeText(this, "Export failed: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun clearLogs() {
        with(activity) {
            AppLogger.clearLogBuffer()
            tvLogBuffer.text = ""
        }
    }

    /** Stop the engines a test left running (the screen is closing). */
    fun release() {
        micTestStop?.set(true)
        probeSource?.cancel()
        cleanupSttDiagnosticEngine()
        if (wakeWordTestEngine != null) {
            wakeWordTestEngine?.release()
            wakeWordTestEngine = null
            activity.sendToVoiceService(app.wakelark.service.VoiceService.ACTION_RESUME_MANUAL_MIC)
        }
    }
}

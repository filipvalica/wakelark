package app.wakelark.api

import android.content.Context
import app.wakelark.util.AppLogger
import app.wakelark.settings.SettingsManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Pings the server's /health endpoint every 30 s.
 * Exposes ConnectionState as a StateFlow so the service and UI can react to
 * network changes without polling manually.
 */
class ConnectionMonitor(context: Context) {

    sealed class ConnectionState {
        object Unknown : ConnectionState()
        object Connecting : ConnectionState()
        data class Connected(val responseTimeMs: Long) : ConnectionState()
        data class Error(val msg: String) : ConnectionState()
    }

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Unknown)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    // Rate-limit error logs to once per 5 minutes
    private var lastErrorLogAt = 0L
    private val ERROR_LOG_INTERVAL_MS = 5 * 60 * 1000L

    private val settingsManager = SettingsManager.getInstance(context)
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private var monitorJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /** Last time we received a successful /health response */
    var lastHealthyAt: Long = 0L
        private set

    fun start() {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch {
            while (isActive) {
                pingOnce()
                delay(30_000L)
            }
        }
    }

    fun stop() {
        monitorJob?.cancel()
        monitorJob = null
    }

    private suspend fun pingOnce() {
        val url = settingsManager.getServerUrl()
        if (url.isBlank()) {
            _state.value = ConnectionState.Error("server address not set")
            return
        }
        val token = settingsManager.getApiToken()

        _state.value = ConnectionState.Connecting

        // Built in one place with the guided setup's "Test connection" (HealthProbe).
        val request = HealthProbe.request(url, token)

        val startTime = System.currentTimeMillis()
        try {
            client.newCall(request).execute().use { response ->
                val duration = System.currentTimeMillis() - startTime
                if (response.isSuccessful) {
                    lastHealthyAt = System.currentTimeMillis()
                    _state.value = ConnectionState.Connected(duration)
                    AppLogger.d("ConnectionMonitor", "Healthy: ${duration}ms")
                } else {
                    val msg = "HTTP ${response.code}"
                    _state.value = ConnectionState.Error(msg)
                    AppLogger.w("ConnectionMonitor", "Unhealthy: $msg")
                }
            }
        } catch (e: Exception) {
            val msg = e.message ?: "Connection failed"
            _state.value = ConnectionState.Error(msg)
            // Rate-limit: log error message at most once per 5 minutes
            val now = System.currentTimeMillis()
            if (now - lastErrorLogAt > ERROR_LOG_INTERVAL_MS) {
                AppLogger.e("ConnectionMonitor", "Connection error: $msg")
                lastErrorLogAt = now
            }
        }
    }

    fun shutdown() {
        stop()
        scope.cancel()
    }
}

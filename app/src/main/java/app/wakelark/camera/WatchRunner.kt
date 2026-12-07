package app.wakelark.camera

import android.graphics.Bitmap
import android.os.Handler
import android.os.SystemClock
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.wakelark.api.AssistantApiClient
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger
import kotlinx.coroutines.*

/**
 * Watch mode ("watch me work"): the camera screen's change gate offers a frame, one glance at a time goes to the
 * server, and a remark is spoken only when the phone is otherwise quiet and the remark limiter allows it.
 */
class WatchRunner(private val service: LifecycleService, private val handler: Handler, private val host: Host) {
    interface Host {
        val settings: SettingsManager
        val assistantApi: AssistantApiClient
        /** A question look is queued or running. */
        val lookBusy: Boolean
        /** Nothing else is going on: no turn, question look or call, and the user is not mid-sentence. */
        fun quiet(): Boolean
        fun openCameraMode(text: String, watch: Boolean)
        fun lookContext(): String
        fun noteLookCost(json: String): Double
        fun keepStill(bytes: ByteArray)
        fun jpeg(b: Bitmap): ByteArray
        fun userLine(text: String)
        fun sayLocal(line: String)
        fun appendAssistantMessage(text: String)
        fun speakUnprompted(say: String)
    }

    /** A glance is in flight. */
    val busy get() = watchJob?.isActive == true

    /** Drops the glance in flight (a question goes first; the service is stopping). */
    fun cancel() { watchJob?.cancel() }

    private var watchJob: Job? = null
    private val remarkLimiter = RemarkLimiter()

    /** "Watch me work": camera mode (opened if need be) plus the screen's change gate. */
    fun startWatching(text: String, quiet: Boolean) {
        remarkLimiter.reset()
        CameraMode.setWatching(true, quiet)
        if (!CameraMode.isActive) { host.openCameraMode(text, watch = true); return }
        val say = WatchRemarks.confirmation(host.settings.getWatchRemarks(), quiet)
        host.userLine(text)
        host.sayLocal(say)
    }

    /** On the camera's analysis thread: the gate fired. True when this frame will be sent. */
    fun watchFrameOffered(frame: Bitmap, change: Double): Boolean {
        if (CameraMode.thermal.value == WatchPolicy.Thermal.PAUSED || watchJob?.isActive == true || !host.quiet()) {
            CameraMode.stats?.droppedBusy()
            return false
        }
        handler.post { runWatch(frame, change) }
        return true
    }

    private fun runWatch(frame: Bitmap, change: Double) {
        val baseUrl = host.settings.getServerUrl()
        if (baseUrl.isBlank() || !CameraMode.isActive) return
        val token = host.settings.getApiToken()
        val quiet = CameraMode.watchQuiet
        CameraMode.stats?.sentFrame()
        CameraMode.framesSent++
        CameraMode.lastFrameSentMs = SystemClock.elapsedRealtime()
        CameraMode.setStatus(CameraMode.Status.SENT)
        watchJob = service.lifecycleScope.launch {
            try {
                val frameJpeg = withContext(Dispatchers.Default) { host.jpeg(frame) }
                val body = org.json.JSONObject()
                    .put("session_id", host.settings.getPreviousResponseIdOrNull() ?: org.json.JSONObject.NULL)
                    .put("image", java.util.Base64.getEncoder().encodeToString(frameJpeg))
                    .put("width", frame.width).put("height", frame.height)
                    .put("mode", "watch").put("quiet", quiet)
                    .put("question", "")
                    .put("context", host.lookContext())
                val t0 = SystemClock.elapsedRealtime()
                val r = host.assistantApi.look(baseUrl, token, body) { if (!host.lookBusy) CameraMode.setStatus(CameraMode.Status.THINKING) }
                val ms = SystemClock.elapsedRealtime() - t0
                when (r) {
                    is AssistantApiClient.LookResult.Answer -> {
                        val cost = host.noteLookCost(r.json)
                        CameraMode.stats?.cost(cost)
                        val a = LookAnswer.parse(r.json, frame.width, frame.height, watch = true)
                        AppLogger.i(TAG, "Watch: answer in $ms ms, change=${"%.1f".format(change)}, speak=${a?.speak}, cost=\$${"%.4f".format(cost)}")
                        if (a != null) onWatchAnswer(frame, frameJpeg, a, change)
                    }
                    is AssistantApiClient.LookResult.Failed -> AppLogger.w(TAG, "Watch failed: ${r.code} ${r.message}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.w(TAG, "Watch crashed: ${e.javaClass.simpleName} ${e.message}")
            } finally {
                if (!host.lookBusy) CameraMode.setStatus(CameraMode.Status.IDLE)
            }
        }
    }

    private fun onWatchAnswer(frame: Bitmap, frameJpeg: ByteArray, a: LookAnswer, change: Double) {
        val stats = CameraMode.stats
        if (!a.speak || a.say.isBlank() || a.handOff) { stats?.silentFrame(); return }
        // The user may have started talking, or a turn begun, while the glance was away.
        if (!host.quiet()) { stats?.suppressedRemark(); AppLogger.i(TAG, "Watch: remark dropped, the phone got busy"); return }
        val now = SystemClock.elapsedRealtime()
        if (!remarkLimiter.allow(now, change)) { stats?.suppressedRemark(); AppLogger.i(TAG, "Watch: remark held back, one was spoken under 2 minutes ago"); return }
        remarkLimiter.spoke(now)
        stats?.spokeRemark()
        CameraMode.show(CameraMode.Shown(frame, a))
        host.keepStill(frameJpeg)
        AppLogger.i(TAG, "Watch: remark, ${a.boxes.size} boxes, say=${a.say.take(60)}")
        host.appendAssistantMessage(a.say)
        host.speakUnprompted(a.say)
    }

    /** The phone getting hot pauses watching; say so once. */
    fun watchThermalChanged(level: WatchPolicy.Thermal) {
        if (!CameraMode.isWatching) return
        AppLogger.i(TAG, "Watch: thermal $level")
        if (level == WatchPolicy.Thermal.PAUSED && host.quiet()) {
            val say = "The phone is getting hot, so I've paused watching."
            host.appendAssistantMessage(say)
            host.speakUnprompted(say)
        }
    }

    private companion object { const val TAG = "VoiceService" }
}

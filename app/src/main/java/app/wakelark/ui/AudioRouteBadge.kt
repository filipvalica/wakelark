package app.wakelark.ui

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.TextView
import androidx.core.content.ContextCompat
import app.wakelark.R
import app.wakelark.audio.CallState
import app.wakelark.audio.LiveStatus
import app.wakelark.audio.RouteBadgeState
import app.wakelark.audio.RouteLabel
import app.wakelark.audio.RouteStatus
import app.wakelark.util.AppLogger

/**
 * The header's audio route ("Example Buds", "Car", "Phone"), green; when it changes or drops it
 * turns red for [RouteBadgeState.FLASH_MS]. Shown only; no sound and no notification. The label
 * and the change rule are in audio/RouteBadge.kt. v54: the same line also names the mic that is live, "Noisy",
 * "In a call" and why talk-over is paused ([RouteStatus]), refreshed every [REFRESH_MS].
 */
class AudioRouteBadge(private val context: Context, private val view: TextView) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private val state = RouteBadgeState()
    private var started = false
    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refresh()
    }
    private val endFlash = Runnable { render() }
    private val tick = object : Runnable {
        override fun run() {
            if (!started) return
            render()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    fun start() {
        if (started) return
        started = true
        try { audio.registerAudioDeviceCallback(callback, handler) } catch (e: Exception) { AppLogger.w(TAG, "route callback skipped: ${e.javaClass.simpleName}") }
        view.maxWidth = (200 * context.resources.displayMetrics.density).toInt()
        refresh()
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, REFRESH_MS)
    }

    fun stop() {
        if (!started) return
        started = false
        try { audio.unregisterAudioDeviceCallback(callback) } catch (_: Exception) { }
        handler.removeCallbacks(endFlash)
        handler.removeCallbacks(tick)
    }

    private fun refresh() {
        val label = try { currentLabel() } catch (e: Exception) { AppLogger.w(TAG, "route read skipped: ${e.javaClass.simpleName}"); return }
        val changed = state.update(label, SystemClock.elapsedRealtime())
        render()
        if (changed) {
            AppLogger.i(TAG, "Audio route now $label")
            handler.removeCallbacks(endFlash)
            handler.postDelayed(endFlash, RouteBadgeState.FLASH_MS)
        }
    }

    private fun currentLabel(): String {
        val ui = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        val car = ui?.currentModeType == Configuration.UI_MODE_TYPE_CAR
        val devs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { RouteLabel.Dev(it.type, it.productName?.toString().orEmpty()) }
        return RouteLabel.label(devs, car)
    }

    private fun render() {
        val label = state.label ?: return
        val flashing = state.flashing(SystemClock.elapsedRealtime())
        val call = try { CallState.inCall(context) } catch (_: Exception) { false }
        val status = RouteStatus.State(
            label = label, mic = LiveStatus.mic, noisy = LiveStatus.noisy,
            inCall = call, callApp = LiveStatus.callApp ?: if (call && !CallState.voipActive) "phone" else null,
            talkOverPaused = LiveStatus.talkOverPaused ?: if (call && LiveStatus.mic != null) "call" else null,
            deviceSilent = app.wakelark.audio.MicGuardState.anySilent(),
        )
        view.text = RouteStatus.line(status) + (app.wakelark.texts.MessageMute.status(context)?.let { RouteStatus.SEPARATOR + it } ?: "")
        view.contentDescription = context.getString(R.string.audio_route_description, RouteStatus.description(status))
        view.setTextColor(ContextCompat.getColor(context, if (flashing) R.color.status_error_text else R.color.status_connected_text))
    }

    private companion object { const val TAG = "AudioRoute"; const val REFRESH_MS = 2_000L }
}

package app.wakelark.audio

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.media.AudioDeviceInfo
import android.media.AudioManager

/** Reads the phone's current audio route for [WakeFilterPolicy.routeOf]. No Bluetooth permission needed. */
object AudioRouteProbe {
    fun current(context: Context): AudioRoute {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val ui = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        val carMode = ui?.currentModeType == Configuration.UI_MODE_TYPE_CAR
        val outs = try { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type } } catch (_: Exception) { emptyList() }
        // The connected output devices decide, not the app's own call link: opening or closing
        // the headset mic link for a conversation must not flip the route (see handsFreeType).
        val handsFree = outs.any { WakeFilterPolicy.handsFreeType(it) }
        val wired = outs.any { it == AudioDeviceInfo.TYPE_WIRED_HEADSET || it == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it == AudioDeviceInfo.TYPE_USB_HEADSET }
        return WakeFilterPolicy.routeOf(carMode, handsFree, wired)
    }
}

package app.wakelark.audio

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.media.AudioDeviceInfo
import android.media.AudioManager
import app.wakelark.wakeword.DeviceBook

/**
 * The audio devices connected now, for the device log and the mic rule: Bluetooth and wired outputs by
 * name, each marked with whether an input of the same device is offered (its own mic). The same device types
 * as `WakeClips.outputs`, so a device id matches the output part of the wake route keys.
 */
object ConnectedDevices {
    private val OUTPUT_TYPES = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET,
    )

    fun read(context: Context): List<DeviceBook.Connected> = try {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val ui = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        val car = ui?.currentModeType == Configuration.UI_MODE_TYPE_CAR
        val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in OUTPUT_TYPES && !it.productName.isNullOrBlank() }
        val ins = am.getDevices(AudioManager.GET_DEVICES_INPUTS).filter { WakeMicChoice.isDeviceMic(it.type) }
        val names = outs.map { it.productName.toString() }.distinct()
        names.map { name ->
            val kinds = outs.filter { it.productName.toString() == name }.map { it.type }
            val wired = kinds.all { it == AudioDeviceInfo.TYPE_WIRED_HEADSET || it == AudioDeviceInfo.TYPE_USB_HEADSET }
            val kind = if (wired) "Wired" else if (car) "Car" else "Bluetooth"
            val mic = ins.any { it.productName.toString() == name } || (names.size == 1 && ins.isNotEmpty())
            DeviceBook.Connected(name, kind, mic)
        }
    } catch (_: Exception) {
        emptyList()
    }
}

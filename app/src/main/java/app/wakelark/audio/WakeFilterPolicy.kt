package app.wakelark.audio

import android.media.AudioDeviceInfo

/**
 * The road-noise filter as Auto / On / Off. Auto switches the filter on by itself when the
 * audio route is a car or a Bluetooth hands-free link (engine and road rumble), and the
 * noise helper can add it when the measured level stays high. The old on/off switch
 * (`wake_filter`) keeps its key; the mode is a new key derived from it on first read.
 */
enum class WakeFilterMode {
    AUTO, ON, OFF;

    companion object {
        /**
         * [stored] is `wake_filter_mode` if saved. Otherwise an install that saved the old
         * switch keeps its choice (true On, false Off); one that never touched it gets Auto.
         */
        fun derive(stored: String?, legacyPresent: Boolean, legacyValue: Boolean): WakeFilterMode =
            entries.firstOrNull { it.name.equals(stored, ignoreCase = true) }
                ?: if (legacyPresent) (if (legacyValue) ON else OFF) else AUTO
    }
}

/** Where the sound goes. Car mode and any connected Bluetooth audio device (a car head unit or hands-free kit, earbuds, a headset) count as [HANDS_FREE_OR_CAR]; the phone speaker and wired headsets do not. */
enum class AudioRoute { PHONE, WIRED, HANDS_FREE_OR_CAR }

object WakeFilterPolicy {
    /** The filter setting to start the listener with. */
    fun resolve(mode: WakeFilterMode, route: AudioRoute): Boolean = when (mode) {
        WakeFilterMode.ON -> true
        WakeFilterMode.OFF -> false
        WakeFilterMode.AUTO -> route == AudioRoute.HANDS_FREE_OR_CAR
    }

    /** The listener adds the filter on measured noise only in Auto. */
    fun noiseMayAdd(mode: WakeFilterMode) = mode == WakeFilterMode.AUTO

    fun logLine(mode: WakeFilterMode, route: AudioRoute, on: Boolean) =
        "Road-noise filter ${if (on) "on" else "off"} (${mode.name.lowercase()}, route ${route.name.lowercase()})"

    /**
     * A connected Bluetooth audio output. Media (A2DP), call (SCO) and low-energy types all
     * count, so the answer is the same whether or not the app is holding its own call link
     * for a conversation (an SCO-only test flipped the filter on every turn).
     */
    fun handsFreeType(deviceType: Int): Boolean = when (deviceType) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> true
        else -> false
    }

    /** Classifies Android device-type ints so the rule is testable without a phone. */
    fun routeOf(carMode: Boolean, handsFreeDevice: Boolean, wiredDevice: Boolean): AudioRoute = when {
        carMode || handsFreeDevice -> AudioRoute.HANDS_FREE_OR_CAR
        wiredDevice -> AudioRoute.WIRED
        else -> AudioRoute.PHONE
    }
}

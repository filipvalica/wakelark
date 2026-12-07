package app.wakelark.settings

import android.content.Context
import app.wakelark.audio.ConnectedDevices
import app.wakelark.wakeword.DeviceBook
import app.wakelark.wakeword.KwsWakeWordEngine

/**
 * Loads and saves the device book ([DeviceBook]) through Settings. The first load after the update moves the
 * two retired global settings, mic gain and road-noise filter, onto every known device: the stored values become
 * the defaults a new device starts with and the starting values of each device the wake gain book already knows
 * ("Phone alone" always). The old keys stay in place, so a downgrade finds its values.
 */
object DeviceStore {
    /** Reads the book from Settings into the shared instance; migrates on the first run. */
    fun load(sm: SettingsManager, nowMs: Long = System.currentTimeMillis()): DeviceBook {
        val book = KwsWakeWordEngine.devices
        val text = sm.getDeviceBook()
        if (text.isBlank()) {
            KwsWakeWordEngine.gains.load(sm.getWakeProfiles())
            book.migrate(sm.getMicGain(), sm.getWakeFilterMode(), DeviceBook.idsFromRouteKeys(KwsWakeWordEngine.gains.profileKeys()), nowMs)
            sm.setDeviceBook(book.dump())
        } else book.load(text)
        return book
    }

    fun save(sm: SettingsManager) = sm.setDeviceBook(KwsWakeWordEngine.devices.dump())

    /** The record that applies now (connected device with a mic, else Phone alone). */
    fun current(context: Context, sm: SettingsManager): DeviceBook.Device {
        val book = load(sm)
        return book.current(ConnectedDevices.read(context))
    }
}

package app.wakelark.audio

/**
 * The audio route shown in the header next to the server status: the earbuds' or the car's name,
 * "Wired", or "Phone". Pure, so the label rule and the change detection are table-tested
 * without a phone. [AudioRouteBadge] (ui/) feeds it from Android's connected output devices.
 */
object RouteLabel {
    const val PHONE = "Phone"
    const val WIRED = "Wired"
    const val CAR = "Car"
    const val BLUETOOTH = "Bluetooth"
    const val MAX_CHARS = 22

    /** One connected output device: Android's type int and its product name (may be blank). */
    data class Dev(val type: Int, val name: String)

    // AudioDeviceInfo types: 7 BLUETOOTH_SCO, 8 BLUETOOTH_A2DP, 23 HEARING_AID, 26 BLE_HEADSET, 27 BLE_SPEAKER, 30 BLE_BROADCAST.
    private val SPACES = Regex("\\s+")
    private val BLUETOOTH_TYPES = setOf(7, 8, 23, 26, 27, 30)
    // 3 WIRED_HEADSET, 4 WIRED_HEADPHONES, 22 USB_HEADSET.
    private val WIRED_TYPES = setOf(3, 4, 22)

    /** A Bluetooth device wins (its name), then a wired headset, then car mode, else the phone itself. */
    fun label(devices: List<Dev>, carMode: Boolean): String {
        val bt = devices.filter { it.type in BLUETOOTH_TYPES }
        if (bt.isNotEmpty()) {
            val named = bt.map { clean(it.name) }.firstOrNull { it.isNotEmpty() }
            return named ?: if (carMode) CAR else BLUETOOTH
        }
        if (devices.any { it.type in WIRED_TYPES }) return WIRED
        return if (carMode) CAR else PHONE
    }

    private fun clean(name: String): String {
        val one = name.replace(SPACES, " ").trim()
        return if (one.length <= MAX_CHARS) one else one.take(MAX_CHARS - 1).trimEnd() + "…"
    }
}

/**
 * Remembers the last label. A different one is a change (earbuds in, earbuds out, car on): the
 * header flashes it red for [flashMs]. The first label seen is not a change.
 */
class RouteBadgeState(private val flashMs: Long = FLASH_MS) {
    var label: String? = null
        private set
    private var flashUntil = Long.MIN_VALUE

    /** True when [newLabel] differs from the one before (the flash starts now). */
    fun update(newLabel: String, nowMs: Long): Boolean {
        val before = label
        label = newLabel
        if (before == null || before == newLabel) return false
        flashUntil = nowMs + flashMs
        return true
    }

    fun flashing(nowMs: Long): Boolean = nowMs < flashUntil

    companion object { const val FLASH_MS = 5_000L }
}

package app.wakelark.audio

/**
 * Which microphone one audio device uses: one visible rule per device, the same for wake listening
 * (idle and during replies) and for the conversation recognizer.
 *
 * Auto: the device's own mic whenever it has one and is connected; the phone mic when nothing is connected.
 * A calibration may move Auto to the phone mic, but only when the phone mic heard the user clearly better
 * ([app.wakelark.wakeword.MicPick]). Device mic / Phone mic force a choice. Pure, so the table is tested.
 */
enum class MicOverride {
    AUTO, DEVICE, PHONE;

    val stored get() = name.lowercase()

    companion object {
        fun of(s: String?): MicOverride = entries.firstOrNull { it.name.equals(s, ignoreCase = true) } ?: AUTO
    }
}

enum class Mic {
    DEVICE, PHONE;

    val label get() = if (this == DEVICE) "Device mic" else "Phone mic"
}

enum class MicWhy { DEFAULT, CALIBRATED, SET_BY_YOU, SILENT }

data class MicDecision(val mic: Mic, val why: MicWhy, val calibratedAtMs: Long? = null) {
    val micLabel get() = mic.label

    /** "default", "calibrated 5 Nov" or "set by you"; [date] formats the calibration time. */
    fun whyText(date: (Long) -> String): String = when (why) {
        MicWhy.DEFAULT -> "default"
        MicWhy.CALIBRATED -> "calibrated ${calibratedAtMs?.let(date) ?: ""}".trim()
        MicWhy.SET_BY_YOU -> "set by you"
        MicWhy.SILENT -> MicGuard.REASON
    }
}

object MicRule {
    /**
     * [deviceMicConnected]: the device has a mic and it is connected now. [calibratedMic] / [calibratedAtMs]:
     * the mic a calibration picked for this device, if one ran. [silent]: the guard found the device mic silent since it connected.
     */
    fun decide(override: MicOverride, deviceMicConnected: Boolean, calibratedMic: Mic?, calibratedAtMs: Long?, silent: Boolean = false): MicDecision = when {
        override == MicOverride.PHONE -> MicDecision(Mic.PHONE, MicWhy.SET_BY_YOU)
        !deviceMicConnected -> MicDecision(Mic.PHONE, MicWhy.DEFAULT)
        // The guard found the device mic silent on this connection (v54 round 2, [MicGuard]): the phone mic, whatever Auto or a calibration said.
        silent -> MicDecision(Mic.PHONE, MicWhy.SILENT)
        override == MicOverride.DEVICE -> MicDecision(Mic.DEVICE, MicWhy.SET_BY_YOU)
        calibratedMic != null -> MicDecision(calibratedMic, MicWhy.CALIBRATED, calibratedAtMs)
        else -> MicDecision(Mic.DEVICE, MicWhy.DEFAULT)
    }
}

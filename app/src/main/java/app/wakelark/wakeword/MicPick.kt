package app.wakelark.wakeword

import app.wakelark.audio.Mic

/**
 * The calibration's choice of mic. Each mic is measured in turn with the phone where the user keeps it
 * with this device: five seconds of quiet, then the phrase five times. Auto keeps the device's own mic unless
 * the phone mic heard the user clearly better ([CLEARLY_BETTER_DB] of signal over the floor), or the device
 * mic heard nothing usable. Pure.
 */
object MicPick {
    const val CLEARLY_BETTER_DB = 6f

    data class Pass(
        val mic: Mic,
        val floorDb: Float,
        val tries: Int,
        val detections: Int,
        val speechPeakDb: Float?,
        val gainDb: Float?,
    ) {
        val snrDb: Float? get() = speechPeakDb?.let { it - floorDb }
        val usable get() = speechPeakDb != null
    }

    enum class Reason { ONLY_PHONE, DEVICE_USABLE, PHONE_CLEARLY_BETTER, DEVICE_DEAF, NOTHING_HEARD }

    data class Pick(val mic: Mic?, val reason: Reason, val chosen: Pass?)

    /** [device] is null when no device was connected (Phone alone). */
    fun pick(device: Pass?, phone: Pass?): Pick {
        if (device == null) return if (phone?.usable == true) Pick(Mic.PHONE, Reason.ONLY_PHONE, phone) else Pick(null, Reason.NOTHING_HEARD, null)
        val dUse = device.usable
        val pUse = phone?.usable == true
        return when {
            !dUse && pUse -> Pick(Mic.PHONE, Reason.DEVICE_DEAF, phone)
            dUse && !pUse -> Pick(Mic.DEVICE, Reason.DEVICE_USABLE, device)
            !dUse && !pUse -> Pick(null, Reason.NOTHING_HEARD, null)
            phone!!.snrDb!! >= device.snrDb!! + CLEARLY_BETTER_DB || (device.detections == 0 && phone.detections > 0) ->
                Pick(Mic.PHONE, Reason.PHONE_CLEARLY_BETTER, phone)
            else -> Pick(Mic.DEVICE, Reason.DEVICE_USABLE, device)
        }
    }

    /** The spoken result, [name] being the device's name ("the car"). */
    fun summary(p: Pick, name: String): String = when (p.reason) {
        Reason.ONLY_PHONE -> "Done. I will use the phone mic.${chosenDetail(p.chosen)}"
        Reason.DEVICE_USABLE -> "Done. I will use the mic of $name.${chosenDetail(p.chosen)}"
        Reason.PHONE_CLEARLY_BETTER -> "Done. The phone mic heard you clearly better than the mic of $name, so I will use the phone mic.${chosenDetail(p.chosen)}"
        Reason.DEVICE_DEAF -> "The mic of $name did not hear you, so I will use the phone mic.${chosenDetail(p.chosen)}"
        Reason.NOTHING_HEARD -> "I didn't hear anything on either mic. Check the microphones and try again."
    }

    private fun chosenDetail(c: Pass?) = (c?.let { " I heard you ${it.detections} of ${it.tries} times on it." } ?: "") +
        (c?.gainDb?.let { " Starting gain ${Math.round(it)} decibels." } ?: "")

    /** The spoken steps for the second mic. */
    fun phoneStep(name: String) = "Now the phone mic. Keep the phone where you normally keep it with $name. Stay quiet for five seconds after the tone, then say the phrase five times."
}

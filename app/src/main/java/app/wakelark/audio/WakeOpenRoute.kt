package app.wakelark.audio

/**
 * Where the wake recorder opens. The device's mic over a Bluetooth call link is only worth opening once
 * the link is up; before that the recorder starts on the phone mic and moves when the link comes up.
 */
object WakeOpenRoute {
    enum class First { AS_PLANNED, PHONE_THEN_MOVE }

    /** [planDevice]: the mic rule wants the device's mic. [targetType]: the input it would pin (AudioDeviceInfo type). */
    fun first(planDevice: Boolean, targetType: Int?, linkUp: Boolean, phoneMicOffered: Boolean): First =
        if (planDevice && targetType == WakeMicChoice.TYPE_BLUETOOTH_SCO && !linkUp && phoneMicOffered) First.PHONE_THEN_MOVE else First.AS_PLANNED

    const val LOG_WAIT = "Wake mic: Bluetooth link not up yet, starting on the phone mic and moving when it is"
    const val LOG_MOVE = "Wake mic: Bluetooth link is up, moving to the device mic"
}

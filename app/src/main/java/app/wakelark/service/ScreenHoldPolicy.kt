package app.wakelark.service

/**
 * "Keep phone on when charging with this device" (Settings, Wake word, Devices, one switch per device). A phone
 * docked in the car kept turning its screen off and locking, so every look at it needed an unlock. The screen
 * is held on only while all three are true: the app is armed, the phone is charging, and a device with the switch
 * on is connected. Any one going away lets the screen time out as usual. Pure.
 */
object ScreenHoldPolicy {
    enum class Action { ACQUIRE, RELEASE, NONE }

    fun shouldHold(armed: Boolean, charging: Boolean, deviceWithSwitchConnected: Boolean): Boolean =
        armed && charging && deviceWithSwitchConnected

    fun action(want: Boolean, held: Boolean): Action = when {
        want && !held -> Action.ACQUIRE
        !want && held -> Action.RELEASE
        else -> Action.NONE
    }

    /** Why the hold ended or is not taken, for the log. */
    fun why(armed: Boolean, charging: Boolean, deviceWithSwitchConnected: Boolean): String = when {
        !armed -> "not armed"
        !charging -> "not charging"
        !deviceWithSwitchConnected -> "no connected device has the switch on"
        else -> "charging with a device that has the switch on"
    }
}

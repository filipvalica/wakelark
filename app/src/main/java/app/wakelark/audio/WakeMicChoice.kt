package app.wakelark.audio

/**
 * Which microphone the wake listener records from: the one the device's mic rule picked ([MicRule]), the
 * same while idle and while a reply plays. Before v54 the phone mic was pinned for idle listening and the
 * Bluetooth mic was kept only for the talk-over exception; two rules the user could not see. The 2026-11-05
 * drive showed what that cost: 28 arms over a reply on the car mic, none heard.
 *
 * Types are [android.media.AudioDeviceInfo] constants as plain ints so this stays JVM-testable.
 */
object WakeMicChoice {
    const val TYPE_BUILTIN_MIC = 15
    const val TYPE_BLUETOOTH_SCO = 7
    const val TYPE_BLE_HEADSET = 26
    const val TYPE_WIRED_HEADSET = 3
    const val TYPE_USB_HEADSET = 22

    /** Input types that are a connected device's own mic: Bluetooth call link, BLE headset, wired or USB headset. */
    fun isDeviceMic(type: Int?) = type == TYPE_BLUETOOTH_SCO || type == TYPE_BLE_HEADSET || type == TYPE_WIRED_HEADSET || type == TYPE_USB_HEADSET

    enum class Plan { PIN_BUILTIN, PIN_DEVICE, LEAVE_DEFAULT }

    /** [inputTypes]: the input devices Android offers. [want]: what the mic rule decided. */
    fun plan(inputTypes: List<Int>, want: Mic): Plan = when {
        want == Mic.PHONE -> if (TYPE_BUILTIN_MIC in inputTypes) Plan.PIN_BUILTIN else Plan.LEAVE_DEFAULT
        inputTypes.any { isDeviceMic(it) } -> Plan.PIN_DEVICE
        else -> Plan.LEAVE_DEFAULT
    }

    /**
     * The recorder is on the call link although a pin was asked for: pin it again. [attempts] counts the pins
     * already tried on this arm; Android may keep a held link on the headset whatever is preferred, so after
     * [MAX_REPINS] the listener stops asking and carries the gain instead.
     */
    fun needsRepin(routedType: Int?, plan: Plan, attempts: Int = 0): Boolean = attempts < MAX_REPINS && routedType != null && when (plan) {
        Plan.PIN_BUILTIN -> routedType != TYPE_BUILTIN_MIC
        Plan.PIN_DEVICE -> !isDeviceMic(routedType)
        Plan.LEAVE_DEFAULT -> false
    }

    const val MAX_REPINS = 3

    enum class Outcome { PINNED, KEPT_HEADSET, KEPT_PHONE, NOT_ASKED }

    /** What the recorder really got after the pin: read from `routedDevice` once recording has started. */
    fun outcome(plan: Plan, routedType: Int?): Outcome = when (plan) {
        Plan.LEAVE_DEFAULT -> Outcome.NOT_ASKED
        Plan.PIN_BUILTIN -> if (routedType == TYPE_BUILTIN_MIC) Outcome.PINNED else Outcome.KEPT_HEADSET
        Plan.PIN_DEVICE -> if (isDeviceMic(routedType)) Outcome.PINNED else Outcome.KEPT_PHONE
    }

    /** One line per arm (not once per install), so a drive log shows which mic every arm heard. */
    fun armLine(plan: Plan, outcome: Outcome, preferredOk: Boolean?, held: Boolean, routed: String, why: String = ""): String =
        "Wake mic arm: plan=${plan.name.lowercase()} held=$held preferred=${preferredOk ?: "n/a"} routed=$routed -> ${outcome.name.lowercase()}" +
            (if (why.isEmpty()) "" else " ($why)")

    /** How often the listener looks at its own route, in recorder reads (a read is about 100 ms). */
    const val CHECK_EVERY_READS = 5
}

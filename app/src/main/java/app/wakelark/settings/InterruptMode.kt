package app.wakelark.settings

/**
 * "Interrupting": how the reply can be stopped while it is speaking. One choice over two
 * stored switches (barge_in, talk_over) plus the additive key `interrupt_mode` ([stored]) for
 * the one thing the switches cannot say, Auto.
 *
 *  - [AUTO] (default): talk over Isaac when it is quiet; in traffic or road noise only the wake
 *    phrase or stop words. Flags are (on, on); the service reads `interrupt_mode=auto` to
 *    narrow talk-over when the surroundings are loud.
 *  - [TALK]: any speech stops the reply. (on, on).
 *  - [WAKE]: only the wake phrase. (on, off).
 *  - [OFF]: nothing interrupts. (off, off).
 *
 * Without the key, the mode is derived from the old switches: off reads as OFF, wake only as
 * WAKE, both on as AUTO (the new default for what used to be the default).
 * Both need the on-device wake listener, so [enabled] says when the row must be disabled.
 */
enum class InterruptMode(val stored: String, private val named: String, val bargeIn: Boolean, val talkOver: Boolean) {
    AUTO("auto", "Auto", true, true),
    TALK("talk", "Talk over Isaac", true, true),
    WAKE("wake", "Wake word only", true, false),
    OFF("off", "Off", false, false);

    /** Shown and spoken, so "Talk over Isaac" says the name the assistant has now. */
    val label: String get() = named.replace(AssistantName.DEFAULT, AssistantName.current)

    companion object {
        const val KEY = "interrupt_mode"

        fun fromStored(stored: String?): InterruptMode? = entries.firstOrNull { it.stored == stored }

        /** The stored mode when it agrees with the two switches; otherwise derived from the switches. */
        fun derive(stored: String?, bargeIn: Boolean, talkOver: Boolean): InterruptMode {
            val fromSwitches = when {
                !bargeIn -> OFF
                !talkOver -> WAKE
                else -> AUTO
            }
            val s = fromStored(stored) ?: return fromSwitches
            // An older build changed the switches without the key: the switches win.
            return if (s.bargeIn == bargeIn && (s.talkOver == talkOver || !bargeIn)) s else fromSwitches
        }

        /** Whether the choice can do anything: both ways to interrupt need the on-device wake listener. */
        fun enabled(wakeOnDevice: Boolean): Boolean = wakeOnDevice

        fun summary(mode: InterruptMode): String = when (mode) {
            AUTO -> "interrupting auto"
            TALK -> "talk over ${AssistantName.current}"
            WAKE -> "wake word only"
            OFF -> "no interrupting"
        }
    }
}

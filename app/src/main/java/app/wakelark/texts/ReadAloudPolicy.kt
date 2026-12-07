package app.wakelark.texts

/**
 * Whether an incoming message may be announced and read aloud: the master switch, then the
 * per-app list. The list is a deny list (the apps the user switched off), so a messaging app
 * installed later is read until the user chooses otherwise. Sharing a message with the assistant
 * (server upload or the phone-side inbox) follows the same switch and list. Pure Kotlin.
 */
object ReadAloudPolicy {
    fun allowed(masterOn: Boolean, appsOff: Set<String>, pkg: String): Boolean = masterOn && pkg !in appsOff

    /** The deny list after the user ticks [checked] among [shown]: unshown apps keep their state. */
    fun appsOffAfter(previousOff: Set<String>, shown: Collection<String>, checked: Set<String>): Set<String> =
        (previousOff - shown.toSet()) + shown.filter { it !in checked }
}

package app.wakelark.settings

import app.wakelark.commands.PhoneCommand

/**
 * Settings, "Phone commands & camera": the switchable commands in families of related ones,
 * each family with one parent switch. The stored format does not change: the parent switch
 * writes its members' ids to `phone_commands_off` like the member switches do. Every
 * switchable command belongs to exactly one family (tested), so a new one cannot go missing.
 * "What can I say" and "Stop listening" are not switchable and stay fixed on the screen.
 */
enum class PhoneCommandFamily(val title: String, val members: List<PhoneCommand>, val permission: Permission) {
    TIMERS("Timers, reminders and calendar", listOf(PhoneCommand.TIMERS, PhoneCommand.STOPWATCH, PhoneCommand.REMINDERS, PhoneCommand.CALENDAR), Permission.NONE),
    CONTROLS("Alarms, volume and flashlight", listOf(PhoneCommand.ALARMS, PhoneCommand.VOLUME, PhoneCommand.FLASHLIGHT), Permission.NONE),
    CAMERA("Camera and screen", listOf(PhoneCommand.PHOTO, PhoneCommand.CAMERA_MODE, PhoneCommand.SCREENSHOT), Permission.CAMERA),
    CALLS("Calls and texts", listOf(PhoneCommand.CALLS, PhoneCommand.TEXTS), Permission.PHONE),
    MUSIC("Music, apps and replies", listOf(PhoneCommand.MEDIA, PhoneCommand.OPEN_APP, PhoneCommand.REPLY_CONTROLS), Permission.NONE),
    PLACES("Places", listOf(PhoneCommand.PARKING, PhoneCommand.NAVIGATION, PhoneCommand.NEARBY), Permission.LOCATION);

    /** What a family needs from Android to do anything; the screen checks it and shows the state. */
    enum class Permission { NONE, CAMERA, PHONE, LOCATION }

    enum class State { ALL_ON, SOME_ON, ALL_OFF }

    fun state(off: Set<PhoneCommand>): State {
        val on = members.count { it !in off }
        return when (on) {
            members.size -> State.ALL_ON
            0 -> State.ALL_OFF
            else -> State.SOME_ON
        }
    }

    /** "3 of 3 on". */
    fun count(off: Set<PhoneCommand>): String = "${members.count { it !in off }} of ${members.size} on"

    /** The parent switch: all members on, or all off. A mixed family turns all off first. */
    fun withAll(off: Set<PhoneCommand>, on: Boolean): Set<PhoneCommand> =
        if (on) off - members.toSet() else off + members

    /** What a tap on the parent switch does: on only when every member is off. */
    fun toggled(off: Set<PhoneCommand>): Set<PhoneCommand> = withAll(off, state(off) == State.ALL_OFF)

    companion object {
        fun of(c: PhoneCommand): PhoneCommandFamily? = entries.firstOrNull { c in it.members }

        /** The state line under a family: "Camera not allowed. Tap to allow." or null when nothing is missing. */
        fun permissionLine(permission: Permission, allowed: Boolean): String? = if (allowed) null else when (permission) {
            Permission.NONE -> null
            Permission.CAMERA -> "Camera not allowed. Tap to allow."
            Permission.PHONE -> "Calls and contacts not allowed. Tap to allow."
            Permission.LOCATION -> "Location not allowed. Tap to allow."
        }
    }
}

package app.wakelark.testmode

/**
 * What the desk test rig can ask for over adb (see README, Testing). One broadcast action, one `cmd` extra:
 *
 *     on (needs `run`), off, new, voice-on, voice-off, state,
 *     profile (`arg` = a skill name, empty for none: what a tap on the Skills screen does),
 *     set (`arg` = key=value for a setting the voice service reads; the type follows the stored value),
 *     tasks (`arg` = off, old or on: what the Tasks section sees from the server, see api/Tasks),
 *     part (`arg` = `<image path> | <model path>` under the server's CAD folder: a /part card in the chat, as a reply would add),
 *     directive (`arg` = a phone command, e.g. `set an alarm for 7 am`: run as if a reply carried [[do: arg]]),
 *     private-on (the desk speaker counts as private for replies read aloud until test mode ends; said aloud first, v0.75),
 *     reply-clips-on (an arm over a reply that hears no wake uploads its audio as `reply-miss` clips until test mode ends),
 *     plain-reply-mic-on (the wake listener over a reply on the speaker uses the plain mic, not the echo-cancelled one, until test mode ends),
 *     alarm-stop (what Stop on the ring screen does, for every ringing alarm and every ring notification still posted; works with test mode off, for the rig's cleanup)
 *
 * This is only the parsing. Who may send the broadcast is decided by the manifest (the receiver demands the
 * DUMP permission, which the adb shell holds and ordinary apps do not).
 */
sealed class TestModeCommand {
    data class On(val runId: String) : TestModeCommand()
    object Off : TestModeCommand()
    object NewConversation : TestModeCommand()
    data class VoiceMode(val enabled: Boolean) : TestModeCommand()
    object State : TestModeCommand()
    data class Profile(val name: String?) : TestModeCommand()
    data class SetSetting(val key: String, val value: String) : TestModeCommand()
    /** What the Tasks section sees from the server: off (disabled), old (no such route) or on (the real answer). */
    data class TasksMode(val mode: String) : TestModeCommand()
    data class Part(val image: String, val model: String?) : TestModeCommand()
    object AlarmStop : TestModeCommand()
    data class Directive(val text: String) : TestModeCommand()
    object PrivateOn : TestModeCommand()
    object ReplyClipsOn : TestModeCommand()
    object PlainReplyMicOn : TestModeCommand()
    data class Invalid(val reason: String) : TestModeCommand()

    /** The controls change what the app is doing, so they only work while test mode is on. Off, on and state always work. */
    val needsTestMode: Boolean get() = this is NewConversation || this is VoiceMode || this is Profile || this is SetSetting || this is Part || this is TasksMode || this is Directive || this is PrivateOn ||
        this is ReplyClipsOn || this is PlainReplyMicOn

    companion object {
        const val ACTION = "app.wakelark.TEST_MODE"
        const val EXTRA_CMD = "cmd"
        const val EXTRA_RUN = "run"
        const val EXTRA_ARG = "arg"

        fun parse(cmd: String?, run: String?, arg: String? = null): TestModeCommand = when (cmd?.trim()?.lowercase()) {
            "on" -> TestModeHeader.clean(run)?.let { On(it) } ?: Invalid("on needs a run id: 1 to 40 letters, digits, dot, dash or underscore")
            "off" -> Off
            "new" -> NewConversation
            "voice-on" -> VoiceMode(true)
            "voice-off" -> VoiceMode(false)
            "state" -> State
            "profile" -> Profile(arg?.trim()?.takeIf { it.isNotEmpty() })
            "set" -> arg?.split('=', limit = 2)?.takeIf { it.size == 2 && it[0].isNotBlank() }
                ?.let { SetSetting(it[0].trim(), it[1].trim()) } ?: Invalid("set needs arg key=value")
            "tasks" -> arg?.trim()?.lowercase()?.takeIf { it in setOf("off", "old", "on") }?.let { TasksMode(it) } ?: Invalid("tasks needs arg off, old or on")
            "part" -> arg?.split('|', limit = 2)?.map { it.trim() }?.takeIf { it[0].isNotEmpty() }
                ?.let { Part(it[0], it.getOrNull(1)?.takeIf { m -> m.isNotEmpty() }) } ?: Invalid("part needs arg <image> | <model>")
            "alarm-stop" -> AlarmStop
            "private-on" -> PrivateOn
            "reply-clips-on" -> ReplyClipsOn
            "plain-reply-mic-on" -> PlainReplyMicOn
            "directive" -> arg?.trim()?.takeIf { it.isNotEmpty() }?.let { Directive(it) } ?: Invalid("directive needs arg: the phone command")
            null, "" -> Invalid("no cmd; use on, off, new, voice-on, voice-off, state, profile, set, tasks, part, directive, private-on, reply-clips-on, plain-reply-mic-on or alarm-stop")
            else -> Invalid("unknown cmd")
        }
    }
}

/**
 * The stored value for `set`, typed like [existing] (what the setting already holds), or null when it does not fit or
 * nothing is stored yet: the rig only changes a setting the phone already has, so a typo cannot add a new key.
 */
fun typedSetting(existing: Any?, raw: String): Any? = when (existing) {
    is Boolean -> raw.lowercase().toBooleanStrictOrNull()
    is Int -> raw.toIntOrNull()
    is Long -> raw.toLongOrNull()
    is Float -> raw.toFloatOrNull()
    is String -> raw
    else -> null
}

/** The run id and the header it travels in: on every message to the bridge and on every wake clip upload. */
object TestModeHeader {
    const val HEADER = "x-test-run"
    private val ID = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,39}$")

    /** [id] trimmed when it is a safe header value, else null. */
    fun clean(id: String?): String? = id?.trim()?.takeIf { ID.matches(it) }
}

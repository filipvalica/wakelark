package app.wakelark.testmode

import app.wakelark.ui.VoiceSessionState

/** The one-line JSON the `state` command (and every other command) answers with. */
data class TestModeReadout(
    val build: String,
    val conversation: String?,
    val session: String,
    val lastResult: String,
    val testMode: Boolean,
    val runId: String?,
    val voiceMode: Boolean,
    val remainingS: Long,
    /** private-on is in force (the rig checks it survives the renewal before each step). */
    val privateSpeaker: Boolean = false,
    /** The wake-over-reply experiments (reply-clips-on, plain-reply-mic-on) are in force. */
    val replyClips: Boolean = false,
    val plainReplyMic: Boolean = false,
    val error: String? = null,
) {
    /** One line, ASCII only, keys in a fixed order: the rig parses it with any JSON reader. */
    fun toJson(): String {
        val parts = mutableListOf(
            "build" to q(build),
            "conversation" to q(conversation ?: "none"),
            "session" to q(session),
            "last_result" to q(lastResult),
            "test_mode" to q(if (testMode) "on" else "off"),
            "run_id" to q(runId ?: ""),
            "voice_mode" to q(if (voiceMode) "on" else "off"),
            "remaining_s" to remainingS.toString(),
            "private_speaker" to q(if (privateSpeaker) "on" else "off"),
            "reply_clips" to q(if (replyClips) "on" else "off"),
            "plain_reply_mic" to q(if (plainReplyMic) "on" else "off"),
        )
        if (error != null) parts += "error" to q(error)
        return parts.joinToString(",", "{", "}") { (k, v) -> "\"$k\":$v" }
    }

    companion object {
        fun sessionName(s: VoiceSessionState.State): String = when (s) {
            is VoiceSessionState.State.Idle -> "idle"
            is VoiceSessionState.State.Listening -> "listening"
            is VoiceSessionState.State.Processing -> "processing"
            is VoiceSessionState.State.Speaking -> "speaking"
            is VoiceSessionState.State.Error -> "error"
        }

        private fun q(s: String): String {
            val sb = StringBuilder("\"")
            for (c in s) when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c.code < 0x20 || c.code > 0x7e -> sb.append("\\u%04x".format(c.code))
                else -> sb.append(c)
            }
            return sb.append('"').toString()
        }
    }
}

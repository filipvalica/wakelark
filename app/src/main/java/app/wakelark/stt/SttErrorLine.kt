package app.wakelark.stt

/**
 * What to say when the speech recognizer itself failed on the network.
 *
 * The recognizer is Google's and needs a connection. On 2026-10-29 16:37:12 the phone lost its
 * data link mid-drive: he spoke for six seconds, the recognizer waited 20 s and ended with
 * "Network error", and the only sign was the plain "stopped" tone, so he woke it again and
 * repeated himself (the next turn then took 9.8 s to connect). Network, network timeout and
 * server errors get a spoken line; every other code stays a quiet end.
 *
 * Codes are the platform's SpeechRecognizer.ERROR_* values, kept as numbers so this stays a
 * plain function with a unit test.
 */
object SttErrorLine {
    const val NETWORK_TIMEOUT = 1
    const val NETWORK = 2
    const val SERVER = 4

    const val LINE = "I can't reach speech recognition. Check the connection."

    fun forCode(code: Int): String? = if (code == NETWORK_TIMEOUT || code == NETWORK || code == SERVER) LINE else null
}

/**
 * A recognizer that dies after it said it was ready (client error, busy, service disconnected)
 * delivered nothing, so the conversation sat in silence for 20 s until the stuck-listen guard.
 * A blank result lets the service re-listen or end at once. A failure before
 * ready already has its own callback; a stop we asked for closed the session first.
 */
object SttErrorRecovery {
    fun deliverBlank(sessionWasOpen: Boolean, readySinceStart: Boolean): Boolean = sessionWasOpen && readySinceStart
}

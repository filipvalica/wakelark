package app.wakelark.stt

/**
 * What to do when the recognizer itself fails inside a conversation. Network errors have their own
 * policy ([SttRetryPolicy]); this one covers the recognizer's own client errors.
 *
 * 2026-11-05 14:13 (code 5), 14:16 (code 7 right after a setting opened) and 14:17 (a burst of code 5): each ended the
 * conversation, and the user had to say "Hey" again. Now:
 *  - a client error, busy or disconnected recognizer (5, 8, 11) or an audio error (3) is retried after about 1 s, then
 *    after about 5 s, before the normal failure path;
 *  - code 7 (no match) or 6 (speech timeout) within [OWN_ACTION_WINDOW_MS] of the app's own action (a directive that
 *    opened a setting or another screen) is a re-listen, not an end: the app's action is what took the mic.
 *
 * Pure. Codes are the platform's SpeechRecognizer.ERROR_* values.
 */
object RecognizerRetry {
    const val FIRST_RETRY_MS = 1_000L
    const val SECOND_RETRY_MS = 5_000L
    const val OWN_ACTION_WINDOW_MS = 3_000L
    const val RELISTEN_DELAY_MS = 300L
    const val MAX_RELISTENS = 2

    const val ERROR_AUDIO = 3
    const val ERROR_CLIENT = 5
    const val ERROR_SPEECH_TIMEOUT = 6
    const val ERROR_NO_MATCH = 7
    const val ERROR_RECOGNIZER_BUSY = 8
    const val ERROR_DISCONNECTED = 11

    sealed class Action {
        /** Not mine: the engine's own handling applies. */
        object NotMine : Action()
        /** Listen again after [delayMs]; the conversation goes on. */
        data class Retry(val delayMs: Long) : Action()
        /** Retries used up: the normal failure path. */
        object GiveUp : Action()
    }

    fun handles(code: Int) = code == ERROR_AUDIO || code == ERROR_CLIENT || code == ERROR_RECOGNIZER_BUSY || code == ERROR_DISCONNECTED

    /**
     * [attempt]: retries already made for this request (0 for the first error). [sinceOwnActionMs]: time since the app's own
     * action that could have taken the mic (a directive result, a screen opened), or a very large number.
     */
    fun next(code: Int, attempt: Int, sinceOwnActionMs: Long): Action = when {
        handles(code) -> when (attempt) {
            0 -> Action.Retry(FIRST_RETRY_MS)
            1 -> Action.Retry(SECOND_RETRY_MS)
            else -> Action.GiveUp
        }
        (code == ERROR_NO_MATCH || code == ERROR_SPEECH_TIMEOUT) && sinceOwnActionMs in 0..OWN_ACTION_WINDOW_MS ->
            if (attempt < MAX_RELISTENS) Action.Retry(RELISTEN_DELAY_MS) else Action.GiveUp
        else -> Action.NotMine
    }

    fun logLine(code: Int, attempt: Int, delayMs: Long) = "recognizer error $code — listening again in ${delayMs}ms (retry ${attempt + 1})"
}

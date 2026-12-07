package app.wakelark.stt

/**
 * What to do when the recognizer reports a network or server error in the middle of a request.
 *
 * The drive of 2026-11-03 (17:31:41 and 16:48:48): error code 2 on cellular threw away the words already
 * heard and ended the turn with a spoken failure, so the user had to say it all again. Now:
 *  - words heard so far are kept and sent as they are;
 *  - with none, listening restarts after about 1 s, then after about 3 s with on-device recognition
 *    (the phone has the en-US model, so a dropped connection does not matter);
 *  - after about 10 s in all, one plain line (SttErrorLine) and back to the wake word.
 */
object SttRetryPolicy {
    /** SpeechRecognizer.ERROR_NETWORK_TIMEOUT, ERROR_NETWORK and ERROR_SERVER (the constants, kept here so the JVM tests need no Android). */
    const val ERROR_NETWORK_TIMEOUT = SttErrorLine.NETWORK_TIMEOUT
    const val ERROR_NETWORK = SttErrorLine.NETWORK
    const val ERROR_SERVER = SttErrorLine.SERVER

    const val FIRST_RETRY_MS = 1_000L
    const val SECOND_RETRY_MS = 3_000L
    const val GIVE_UP_AFTER_MS = 10_000L

    sealed class Action {
        /** Not one of these errors: the engine's own handling applies. */
        object NotMine : Action()
        /** Send what was heard as the result. */
        data class DeliverPartial(val text: String) : Action()
        /** Listen again after [delayMs]; [offline] asks for on-device recognition. */
        data class Retry(val delayMs: Long, val offline: Boolean) : Action()
        /** Stop trying: the normal failure path (one plain line, back to the wake word). */
        object GiveUp : Action()
    }

    fun handles(code: Int): Boolean = code == ERROR_NETWORK_TIMEOUT || code == ERROR_NETWORK || code == ERROR_SERVER

    /**
     * [heard]: banked segments plus the last partial. [attempt]: retries already made for this request.
     * [sinceFirstErrorMs]: time since this request's first network error (0 for the first).
     */
    fun next(code: Int, heard: String?, attempt: Int, sinceFirstErrorMs: Long): Action {
        if (!handles(code)) return Action.NotMine
        heard?.trim()?.takeIf { it.isNotEmpty() }?.let { return Action.DeliverPartial(it) }
        if (sinceFirstErrorMs >= GIVE_UP_AFTER_MS) return Action.GiveUp
        return when (attempt) {
            0 -> Action.Retry(FIRST_RETRY_MS, offline = false)
            1 -> Action.Retry(SECOND_RETRY_MS, offline = true)
            else -> Action.GiveUp
        }
    }
}

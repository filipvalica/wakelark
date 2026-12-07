package app.wakelark.service

/**
 * Small pure rules the voice service consults. Each is its own declaration so it has its own table test.
 * SttReloadPolicy: whether a Settings save may rebuild the recognizer now.
 * StuckListen: detects a conversation that is open but doing nothing.
 * FollowUpExtension: one more short wait when speech is already arriving as the window ends.
 * ErrorStreak: counts failed turns in a row and reports when the limit is reached.
 * WakeDuringVoice: what the wake phrase does while a conversation is open.
 * ThinkingListener: whether the wake listener runs while a request is out.
 * TypedTurn: a typed turn's reply is spoken only when voice mode is on.
 * CueTiming, AudioFocusPolicy and CallInterrupt are in the audio package, VoiceButtonAction in button,
 * QuestionReprompt in texts.
 */


/** Whether a Settings save may rebuild the speech recognizer now (it was once destroyed mid-sentence). */
object SttReloadPolicy {
    fun reloadNow(manualMicActive: Boolean, voiceActive: Boolean): Boolean = !manualMicActive && !voiceActive
}

/**
 * A conversation that is open but doing nothing: no listener, no speech, no turn in flight.
 * After [AFTER_MS] of that the service re-arms itself instead of sitting deaf (one such conversation sat deaf for 1 min 48 s).
 */
object StuckListen {
    const val AFTER_MS = 20_000L

    fun idleNow(voiceActive: Boolean, listening: Boolean, speaking: Boolean, turnInFlight: Boolean, startingUp: Boolean): Boolean =
        voiceActive && !listening && !speaking && !turnInFlight && !startingUp

    /** The time the idle stretch began (0 when not idle), given the previous value. */
    fun track(idleNow: Boolean, idleSince: Long, now: Long): Long = when {
        !idleNow -> 0L
        idleSince == 0L -> now
        else -> idleSince
    }

    fun stuck(idleSince: Long, now: Long): Boolean = idleSince != 0L && now - idleSince >= AFTER_MS
}

/**
 * The follow-up window fires at a hard deadline. Speech that began just before it, or words
 * already coming in, get one more short wait (the window once ended 230 ms after the user
 * started to speak, and the user had to say it again). Once per window.
 */
object FollowUpExtension {
    const val EXTEND_MS = 2_500L
    /** Speech that began this recently counts as "just started". Echo of our own cue arrives at the start of a window, not near its end. */
    const val RECENT_SPEECH_MS = 1_500L

    fun extendMs(nowMs: Long, speechBeganMs: Long, wordsComing: Boolean, extendedOnce: Boolean): Long {
        if (extendedOnce) return 0L
        val justBegan = speechBeganMs > 0L && nowMs - speechBeganMs in 0..RECENT_SPEECH_MS
        return if (wordsComing || justBegan) EXTEND_MS else 0L
    }
}


/** Consecutive failed turns; at [LIMIT] the session ends with the error tone and drops what was pending (END-6). */
class ErrorStreak {
    var count = 0
        private set

    /** Counts one failed turn; true when the limit has been reached. */
    fun miss(): Boolean {
        count++
        return count >= LIMIT
    }

    fun reset() { count = 0 }
    fun restore(to: Int) { count = to }

    companion object { const val LIMIT = 3 }
}




/**
 * What the wake phrase does while a conversation is open (BRG-1). While the assistant talks it cuts
 * in. While a request is out and nothing has come back it drops the request and opens listening with
 * the start tone, as the voice button does with the cancel tone: whoever says the phrase wants the
 * floor, and waiting out a slow answer to a question they have already changed is the worst outcome.
 */
enum class WakeDuringVoice {
    CUT_IN_SPEECH, DROP_REQUEST_AND_LISTEN, IGNORE;

    companion object {
        fun decide(voiceActive: Boolean, listenerArmed: Boolean, thinking: Boolean): WakeDuringVoice = when {
            !voiceActive || !listenerArmed -> IGNORE
            thinking -> DROP_REQUEST_AND_LISTEN
            else -> CUT_IN_SPEECH
        }
    }
}

/** Whether the wake listener runs while a request is out (BRG-1): the same conditions as arming it for speech, plus a request to wait on. */
object ThinkingListener {
    fun shouldArm(onDeviceListener: Boolean, bargeInSetting: Boolean, inCall: Boolean, voiceActive: Boolean): Boolean =
        onDeviceListener && bargeInSetting && !inCall && voiceActive
}

/**
 * A message typed on the screen goes through the same service as a spoken one (spec section 10). Voice mode on:
 * its reply is spoken, as a voice turn's is. Voice mode off: shown, not spoken. A turn that is not typed always
 * speaks, as before (the voice button works with voice mode off).
 */
object TypedTurn {
    fun speaks(typed: Boolean, voiceMode: Boolean): Boolean = !typed || voiceMode

    /** A typed message sent while a turn is running waits for it; the words of several are kept in order. */
    fun queue(waiting: String?, text: String): String? =
        listOfNotNull(waiting, text.trim().ifEmpty { null }).joinToString(" ").ifEmpty { null }
}

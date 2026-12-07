package app.wakelark.audio

/** What to do with the answer to an audio-focus request. */
object AudioFocusPolicy {
    /** AudioManager.AUDIOFOCUS_REQUEST_GRANTED, as a plain int so the rule runs on the JVM. */
    const val GRANTED = 1

    enum class Verdict { PROCEED, ABORT_FOR_CALL, PROCEED_WITHOUT_FOCUS }

    fun decide(result: Int, inCall: Boolean): Verdict = when {
        result == GRANTED -> Verdict.PROCEED
        inCall -> Verdict.ABORT_FOR_CALL
        else -> Verdict.PROCEED_WITHOUT_FOCUS
    }
}

/** A call that starts while the app is mid-conversation takes the audio; the app lets go. */
object CallInterrupt {
    /** [exempt]: the app is itself announcing the ringing call, which is the one time a call mode is expected. */
    fun shouldAbort(voiceActive: Boolean, inCall: Boolean, exempt: Boolean): Boolean = voiceActive && inCall && !exempt
}

package app.wakelark.service

/**
 * "The phone is mid-flow": it asked a question or is counting down to an action, so the next
 * word the user says is the answer to that and nothing else may take the mic. One predicate for
 * every announcer (a waiting text, a finished timer, a ringing call), so a new announcer cannot
 * steal a "yes" meant for "Send it?" or "Calling Natalie.".
 */
object MidFlow {
    /**
     * @param callFlowBusy the call flow is in any state but idle (choosing, countdown, dictating, confirming)
     * @param textAwaiting the text flow asked something and waits for the answer
     * @param callCountdown "Calling Natalie." is counting down to the dial
     * @param textCountdown "Sending to Alex." is counting down to the send
     */
    fun active(callFlowBusy: Boolean, textAwaiting: Boolean, callCountdown: Boolean, textCountdown: Boolean): Boolean =
        callFlowBusy || textAwaiting || callCountdown || textCountdown
}




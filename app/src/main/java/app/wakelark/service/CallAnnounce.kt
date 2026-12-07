package app.wakelark.service

/** A call answered while the app was still announcing it: the audio mode is the call's now. */
object CallAnnounce {
    /** AudioManager.MODE_IN_CALL as a plain int so the rule runs on the JVM. Not MODE_IN_COMMUNICATION: the app sets that itself for the headset. */
    const val MODE_IN_CALL = 2

    fun answeredDuringLine(announcing: Boolean, audioMode: Int): Boolean = announcing && audioMode == MODE_IN_CALL

    /**
     * The dialer re-posts its ringing notification, so the same ring announces twice. Decide
     * before taking the headset: true when this ring was already announced less than a minute ago.
     */
    fun alreadyAnnounced(nowMs: Long, lastAnnounceMs: Long, ringing: Boolean): Boolean =
        ringing && lastAnnounceMs != 0L && nowMs - lastAnnounceMs in 0 until 60_000L
}

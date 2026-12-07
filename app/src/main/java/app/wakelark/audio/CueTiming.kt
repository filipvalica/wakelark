package app.wakelark.audio

/** How long to hold the headset after a cue so its tail is heard (a Bluetooth link can drop part way into a short tone). */
object CueTiming {
    const val TAIL_MS = 200L

    /** Delay before the headset is released: the clip plus a tail; nothing to wait for when no cue played. */
    fun releaseAfterMs(clipMs: Long): Long = if (clipMs <= 0L) 0L else clipMs + TAIL_MS

    /** Room after the release before another app is started over the freed audio. */
    const val RELEASE_MARGIN_MS = 300L

    /** When an action that starts another app (a player, a screen) may run after the end cue: not before the headset is let go. */
    fun actionDelayMs(wantedMs: Long, releaseAfterMs: Long): Long = maxOf(wantedMs, releaseAfterMs + RELEASE_MARGIN_MS)
}

package app.wakelark.camera

/**
 * How many zoomed pictures a "take a picture of that plate" may take. A moving car, phone or
 * subject blurs a zoomed shot, and the owner does not want to ask again for a clear one
 * (request 2026-10-30 15:20): when the look says the picture is blurred, the phone takes
 * another, up to [MAX_SHOTS] zoomed pictures, then answers with what it has.
 */
object ZoomRetry {
    const val MAX_SHOTS = 3

    /**
     * Whole one-shot look (wide still, look, up to [MAX_SHOTS] zoomed stills and looks). The old
     * 35 s cap cut a third retry off mid-request on a slow link.
     */
    const val ONE_SHOT_CAP_MS = 75_000L

    /** No retake is started after this long, so the last one still has time to be answered. */
    const val RETAKE_UNTIL_MS = 45_000L

    /** True when another zoomed picture should be taken after [shots] were already taken, [elapsedMs] into the look. */
    fun retake(blurred: Boolean, shots: Int, elapsedMs: Long = 0L): Boolean =
        blurred && shots < MAX_SHOTS && elapsedMs < RETAKE_UNTIL_MS

    /** What to say when every shot came back blurred. */
    const val STILL_BLURRED = "Every picture came out blurred. Try again when it is steadier."
}

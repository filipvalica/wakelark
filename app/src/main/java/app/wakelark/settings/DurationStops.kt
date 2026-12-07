package app.wakelark.settings

/**
 * The stops of every duration slider (owner 2026-11-30, backlog 2026-11-29 "stepped duration sliders"): at most about ten,
 * spaced roughly by doubling, so each one is easy to hit with a thumb. Every list holds its setting's default, and
 * the Patience presets' values for the answer pause. A saved value between stops is shown at the nearest stop and kept
 * until the slider is moved.
 */
object DurationStops {
    /** Seconds the assistant may take before the phone gives up. */
    val API_TIMEOUT_S = listOf(5f, 10f, 15f, 20f, 30f, 45f, 60f)
    /** Seconds of quiet that end an answer (Quick 1.2, Normal 2.5, Relaxed 3.5). */
    val ANSWER_PAUSE_S = listOf(1.0f, 1.2f, 1.5f, 2.0f, 2.5f, 3.0f, 3.5f, 4.0f)
    val KEEP_LISTENING_S = listOf(3f, 5f, 8f, 10f, 15f, 20f)
    val WATCH_INTERVAL_S = listOf(10f, 15f, 20f, 30f, 45f, 60f)
    val HELD_REPLY_MIN = listOf(5f, 10f, 15f, 20f, 30f, 45f, 60f)
    val SLEEP_TIMER_MIN = listOf(15f, 30f, 60f, 90f, 120f, 180f, 240f, 480f, 720f, 1440f)
    /** Snooze and how long an unanswered alarm rings. */
    val ALARM_MIN = listOf(1f, 2f, 5f, 10f, 15f, 20f, 30f)

    /** The index of the stop nearest [value]; the lower one on a tie. */
    fun nearest(stops: List<Float>, value: Float): Int = stops.indices.minBy { Math.abs(stops[it] - value) }
}

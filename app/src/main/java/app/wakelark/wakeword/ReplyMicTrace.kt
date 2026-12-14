package app.wakelark.wakeword

/**
 * What the mic heard during one arm that listened over a reply, for the log lines written while that arm
 * runs with no wake phrase heard. The app cannot know a wake was said and missed, and the keyword model
 * gives no score for a phrase it did not detect, so the lines carry what can be measured: how long the
 * arm has run, the gain it started with and has now, and for each second the loudest chunk (before the
 * gain) with the gain in front of the model at that second. Someone who knows when the phrase was said
 * (a test rig, or the user) can then tell "the mic never heard it" from "it was heard at this level and
 * gain and the model missed it".
 *
 * Every second of the arm is in exactly one line: a "so far" line each time [WINDOW_S] seconds fill, and
 * a last line when the arm ends with no wake. A phrase said early in a long reply is therefore still in
 * the log. Pure, so it is table-tested.
 */
class ReplyMicTrace(private val startGainDb: Float) {
    companion object {
        const val CHUNKS_PER_S = 10
        /** Seconds per line, so a line stays short on a long reply. */
        const val WINDOW_S = 20
        /** Arms shorter than this say nothing (a reply cut off at once). */
        const val MIN_CHUNKS = 10
    }

    private val seconds = ArrayList<String>()
    private var chunks = 0
    private var peak = -120f
    private var gainNowDb = startGainDb
    /** The arm second the first entry of [seconds] stands for, counted from 1. */
    private var firstSecond = 1

    /**
     * One 100 ms chunk: its level in dBFS before the gain, and the gain in front of the model.
     * Returns a "so far" line when a window of [WINDOW_S] seconds has filled, else null.
     */
    fun add(chunkDb: Float, gainDb: Float, routeKey: String): String? {
        peak = maxOf(peak, chunkDb)
        gainNowDb = gainDb
        if (++chunks % CHUNKS_PER_S != 0) return null
        seconds.add("${whole(peak)}@${whole(gainDb)}")
        peak = -120f
        return if (seconds.size >= WINDOW_S) text(routeKey, " so far") else null
    }

    /**
     * The last line, for an arm that ended with no wake:
     * `Reply mic, no wake: 9.3 s, wake gain 8.2 -> 23.1 dB, peak@gain per second -55@8 -41@12 ... dBFS@dB (seconds 1-9), phone`,
     * or null for a short arm. A part second at the end is in the length, not in the list.
     */
    fun line(routeKey: String): String? = if (chunks < MIN_CHUNKS) null else text(routeKey, "")

    private fun text(routeKey: String, soFar: String): String {
        val head = "Reply mic, no wake$soFar: ${tenth(chunks / CHUNKS_PER_S.toFloat())} s, wake gain ${tenth(startGainDb)} -> ${tenth(gainNowDb)} dB"
        if (seconds.isEmpty()) return "$head, $routeKey"
        val last = firstSecond + seconds.size - 1
        val out = "$head, peak@gain per second ${seconds.joinToString(" ")} dBFS@dB (seconds $firstSecond-$last), $routeKey"
        firstSecond = last + 1
        seconds.clear()
        return out
    }

    private fun tenth(v: Float) = "%.1f".format(java.util.Locale.US, v)
    private fun whole(v: Float) = "%.0f".format(java.util.Locale.US, v)
}

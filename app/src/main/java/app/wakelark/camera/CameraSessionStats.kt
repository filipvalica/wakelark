package app.wakelark.camera

/** Battery percent lost per 10 minutes, or null with less than a minute of data or no battery reading. */
fun batteryPer10Min(startMs: Long, batteryAtStart: Int, nowMs: Long, battery: Int): Double? {
    val min = (nowMs - startMs) / 60_000.0
    if (batteryAtStart < 0 || battery < 0 || min < 1.0) return null
    return (batteryAtStart - battery) / min * 10.0
}

/**
 * Counters for the whole camera session, watching or not: frames sent, what the look
 * calls cost, answered stills kept, the worst thermal status seen, battery drop per 10 minutes.
 * Logged every 10 minutes and when the screen closes, so the soak is read from the diagnostic log.
 */
class SessionStats(private val startMs: Long, private val batteryAtStart: Int) {
    var costUsd = 0.0; private set
    var kept = 0; private set
    var peakThermal = 0; private set
    var live = 0; private set
    var scene = 0; private set
    var lost = 0; private set
    var compares = 0; private set
    var reacquired = 0; private set

    /** Phase 4: a screen that went live (boxes following), one that used the scene's movement for a box, one that gave up, a look that compared two frames. */
    fun liveFollow() { live++ }
    fun sceneFollow() { scene++ }
    fun liveLost() { lost++ }
    fun reacquired() { reacquired++ }
    fun compared() { compares++ }

    fun cost(usd: Double) { costUsd += usd }
    fun keptStill() { kept++ }
    fun thermal(status: Int) { if (status > peakThermal) peakThermal = status }

    fun line(nowMs: Long, battery: Int, frames: Int): String {
        val per10 = batteryPer10Min(startMs, batteryAtStart, nowMs, battery)?.let { "%.1f".format(it) } ?: "?"
        return "session: ${(nowMs - startMs) / 60_000}min frames=$frames kept=$kept cost=\$${"%.4f".format(costUsd)} " +
            "thermal peak=$peakThermal battery=$battery% (-$per10%/10min)" +
            if (live + scene + lost + compares + reacquired > 0) " live=$live scene=$scene lost=$lost compares=$compares reacquired=$reacquired" else ""
    }
}

/** Session counters for the soak test, read back from the diagnostic log and shown on screen. */
class WatchStats(private val startMs: Long, private val batteryAtStart: Int) {
    var gated = 0; private set
    var spoken = 0; private set
    var silent = 0; private set
    var suppressed = 0; private set
    var dropped = 0; private set
    var costUsd = 0.0; private set

    fun sentFrame() { gated++ }
    fun cost(usd: Double) { costUsd += usd }
    fun spokeRemark() { spoken++ }
    fun silentFrame() { silent++ }
    /** The model had something to say but the limiter, or a busy phone, held it back. */
    fun suppressedRemark() { suppressed++ }
    fun droppedBusy() { dropped++ }

    fun batteryPer10Min(nowMs: Long, battery: Int): Double? = batteryPer10Min(startMs, batteryAtStart, nowMs, battery)

    fun line(nowMs: Long, battery: Int): String {
        val per10 = batteryPer10Min(nowMs, battery)?.let { "%.1f".format(it) } ?: "?"
        return "watch: ${(nowMs - startMs) / 60_000}min gated=$gated spoken=$spoken silent=$silent suppressed=$suppressed " +
            "dropped=$dropped cost=\$${"%.4f".format(costUsd)} battery=$battery% (-$per10%/10min)"
    }
}

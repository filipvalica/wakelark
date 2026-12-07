package app.wakelark.audio

import java.util.concurrent.ConcurrentHashMap

/**
 * The silent device mic guard. While the wake listener records from a connected device's own mic and
 * the link is up, a mic whose input stays at the silence floor is dead: the recorder was opened, nothing came.
 *
 * Evidence, 2026-11-05 drive: 57 of 73 wake arms on the held Bluetooth headset mic heard nothing above -35 dBFS
 * (median best peak -80 dBFS). Over the whole day a working Bluetooth mic never peaked below about -60 dBFS in a
 * 5 s window (its own quiet floor sits at -70 to -60 and any sound lifts the peak), while the dead arms read
 * -75 to -100. [SILENT_PEAK_DB] is -72 dBFS, between the two. With Auto = device mic that would have left the
 * wake word deaf for the whole drive, so after [SILENT_MS] of it the guard asks the engine to move this connection
 * to the phone mic ([MicGuardState] remembers which device until it disconnects and connects again).
 *
 * Pure: fed one chunk level at a time, so the table is tested without a phone.
 */
class MicGuard(private val silentMs: Long = SILENT_MS, private val peakBelowDb: Float = SILENT_PEAK_DB) {
    companion object {
        /** The input must stay at the silence floor this long, counted from the first chunk after the route is held. */
        const val SILENT_MS = 5_000L

        /** A chunk louder than this (mean power, dBFS) proves the mic is alive. The value is -72 dBFS; see the class note. */
        const val SILENT_PEAK_DB = -72f

        const val LOG_LINE = "MicGuard device mic silent -> phone mic"
        const val REASON = "device mic was silent"
        const val BADGE = "Device mic silent"
    }

    enum class Verdict { WATCHING, ALIVE, SILENT }

    private var since = -1L
    private var verdict = Verdict.WATCHING

    /** The route changed or the recorder was reopened: start counting again. */
    fun reset() { since = -1L; verdict = Verdict.WATCHING }

    /**
     * [chunkDb]: mean power of the chunk in dBFS (digital silence reads -120). [watching]: the recorder is on a device
     * mic and its link is held; anything else clears the count. [SILENT] is returned once, then the guard waits for [reset].
     */
    fun add(chunkDb: Float, watching: Boolean, nowMs: Long): Verdict {
        if (!watching) { reset(); return Verdict.WATCHING }
        if (verdict == Verdict.ALIVE) return Verdict.ALIVE
        if (verdict == Verdict.SILENT) return Verdict.WATCHING
        if (since < 0L) since = nowMs
        if (chunkDb > peakBelowDb) { verdict = Verdict.ALIVE; return Verdict.ALIVE }
        if (nowMs - since >= silentMs) { verdict = Verdict.SILENT; return Verdict.SILENT }
        return Verdict.WATCHING
    }
}

/**
 * Which devices' mics the guard found silent on this connection. A device stays flagged until it is no longer
 * connected, so the next connect tries the device mic again. Process-wide, like the other live status, so it
 * outlives the service: the service forgives a device when it leaves and forgives all when it is destroyed.
 */
object MicGuardState {
    private val silent = ConcurrentHashMap<String, Long>()

    fun flag(deviceId: String, nowMs: Long) { silent[deviceId] = nowMs }
    fun isSilent(deviceId: String) = silent.containsKey(deviceId)
    fun anySilent() = silent.isNotEmpty()

    /** Call with the ids connected now: a flagged device that is gone is forgiven. Returns the ids cleared. */
    fun onConnected(connectedIds: Collection<String>): List<String> {
        val gone = silent.keys.filter { it !in connectedIds }
        gone.forEach { silent.remove(it) }
        return gone
    }

    /** The service is going down and nothing will see a device leave: forgive every device. Returns the ids cleared. */
    fun clearAll(): List<String> = silent.keys.toList().also { silent.clear() }
}

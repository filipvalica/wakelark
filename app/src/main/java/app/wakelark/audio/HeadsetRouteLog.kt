package app.wakelark.audio

/**
 * Explains, in the log, which Bluetooth headset a conversation uses and who chose it.
 *
 * WHY: 2026-10-28 20:45 the user asked why replies came from the car's hands-free after
 * starting the car, when the earbuds had been connected in the store. The device log showed
 * the phone's Bluetooth stack replaced the earbuds with the car at 20:42:18 (earbuds call
 * and media links REMOVED, car ADDED, all inside 500 ms, no conversation live), and at
 * 20:42:59 the app held the only headset left. The app did not choose; but nothing in the
 * log said so, and with two headsets connected the "holding" line could name a different
 * device than the one claimed. These helpers make both answers a single log line.
 * Pure Kotlin so it can be unit tested without a phone.
 */
object RouteChoice {
    /**
     * One line for the start of a conversation. [candidates] are the call-capable
     * Bluetooth headsets Android offers, in its order; [chosen] is the one claimed.
     */
    fun explain(candidates: List<String>, chosen: String): String {
        val names = candidates.distinct()
        return if (names.size <= 1) {
            "conversation route: $chosen (the only Bluetooth headset the phone has connected)"
        } else {
            "conversation route: $chosen (first of ${names.size} connected headsets in the phone's order: ${names.joinToString(", ")})"
        }
    }
}

/**
 * Watches Bluetooth call-headset (SCO) arrivals and departures and reports when the phone
 * swaps one headset for a different one within [windowMs], in either order.
 *
 * Android reports each SCO device twice (2026-10-28 20:42:18.889 and .934 for the same
 * earbuds), so a repeat of the last event for the same device is ignored. A lone removal
 * (earbuds put away, 20:56:42) or the same device coming back later (21:00:52) is not a swap.
 */
class HeadsetSwapTracker(private val windowMs: Long = 3000L) {
    private var lastRemoved: String? = null
    private var lastRemovedAt = Long.MIN_VALUE / 2
    private var lastAdded: String? = null
    private var lastAddedAt = Long.MIN_VALUE / 2
    private var lastReported: Pair<String, String>? = null
    private var lastReportedAt = Long.MIN_VALUE / 2

    /** Feed one SCO device event. Returns a log line when it completes a swap, else null. */
    fun onEvent(added: Boolean, name: String, nowMs: Long): String? {
        val swap: Pair<String, String>? = if (added) {
            lastAdded = name
            lastAddedAt = nowMs
            val gone = lastRemoved
            if (gone != null && gone != name && nowMs - lastRemovedAt in 0..windowMs) gone to name else null
        } else {
            lastRemoved = name
            lastRemovedAt = nowMs
            val came = lastAdded
            if (came != null && came != name && nowMs - lastAddedAt in 0..windowMs) name to came else null
        }
        if (swap == null) return null
        // Duplicate callbacks would report the same swap twice; once is enough.
        if (swap == lastReported && nowMs - lastReportedAt <= windowMs) return null
        lastReported = swap
        lastReportedAt = nowMs
        return "Bluetooth headset moved by the phone from ${swap.first} to ${swap.second} " +
            "(not the app's choice); conversations now use ${swap.second}"
    }
}

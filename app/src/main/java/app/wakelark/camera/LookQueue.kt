package app.wakelark.camera

/**
 * When a frame goes to the look call: never more than one in flight, and a newer
 * trigger replaces one already waiting, so a burst of "look, look" sends the latest view once
 * the answer to the first is back. The same trigger twice inside [minGapMs] (a tap on the screen
 * and "look" said together) counts once. Pure Kotlin; the clock is passed in.
 */
class LookQueue<T>(private val minGapMs: Long = 800L) {
    private var inFlight = false
    private var queued: T? = null
    private var lastKey: String? = null
    private var lastAt = Long.MIN_VALUE / 2

    val busy get() = inFlight

    /** Returns the trigger to start now, or null when it was queued (or dropped as a repeat). */
    @Synchronized
    fun submit(trigger: T, key: String, nowMs: Long): T? {
        if (key == lastKey && nowMs - lastAt < minGapMs) return null
        lastKey = key
        lastAt = nowMs
        return resubmit(trigger)
    }

    /**
     * The current frame got its answer (or failed): the queued trigger to start next, if any.
     * The queue is idle afterwards; the caller starts the returned trigger with [resubmit] once
     * the answer has been spoken. It used to stay in flight for it, and a barge-in that dropped
     * the "start it after speaking" step left it in flight for good, so every later look was
     * queued and never sent.
     */
    @Synchronized
    fun done(): T? {
        val next = queued
        queued = null
        inFlight = false
        return next
    }

    /** A trigger handed back by [done], started now: like [submit] without the repeat check, which it already passed. */
    @Synchronized
    fun resubmit(trigger: T): T? {
        if (!inFlight) {
            inFlight = true
            return trigger
        }
        queued = trigger
        return null
    }

    @Synchronized
    fun clear() {
        inFlight = false
        queued = null
    }
}

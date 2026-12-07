package app.wakelark.timers

/**
 * What happens to the spoken repeats of finished timers when one is dismissed from its
 * notification, or when the user speaks. Pure, so the rules can be tested without a service.
 */
object TimerRinging {
    /**
     * Drop timer [id] from [ringing] (repeated until answered), [queue] (waiting to be
     * spoken) and [announced]. Returns true when nothing is left ringing, so the caller cancels
     * the repeat runnable; false while another finished timer still needs its repeats.
     */
    fun <T> dismiss(
        id: Int, ringing: MutableList<T>, queue: MutableCollection<T>,
        announced: MutableSet<Int> = mutableSetOf(), idOf: (T) -> Int,
    ): Boolean {
        ringing.removeAll { idOf(it) == id }
        queue.removeAll { idOf(it) == id }
        announced.remove(id)
        return ringing.isEmpty()
    }

    /**
     * The user said something while timers were ringing; returns the ones that count as
     * answered, already removed from [ringing], [queue] and [announced].
     *
     * Any words after a timer was spoken answer it. Until 2026-10-29 that covered timers
     * that had not been spoken yet: one that finished while the user was mid-sentence or the
     * assistant mid-reply waited for the turn to end, and the words of that very turn cleared
     * it, with its notification, before it was ever said. A timer that was not
     * spoken stays queued, unless [stopSaid] (TimerCommand.isStopAlarm: "stop", "got it"):
     * those after the alarm tone answer every ringing timer, heard or not. "Okay" and "thanks"
     * are not in that family: said to the assistant mid-reply they would clear a timer unheard.
     */
    fun <T> acknowledge(
        ringing: MutableList<T>, queue: MutableCollection<T>, announced: MutableSet<Int>,
        stopSaid: Boolean, idOf: (T) -> Int,
    ): List<T> {
        val answered = ringing.filter { stopSaid || idOf(it) in announced }
        val ids = answered.map(idOf).toSet()
        ringing.removeAll { idOf(it) in ids }
        queue.removeAll { idOf(it) in ids }
        announced.removeAll(ids)
        return answered
    }

    /**
     * The repeats ran out, or voice mode went off: every ringing timer is handed to the
     * insistent notification. Returned so the caller rings them; [ringing], [queue] and
     * [announced] are emptied of them. Leaving a timer in [queue] meant the line was spoken on
     * top of the ringing notification once the line freed, and "got it" then answered nothing.
     */
    fun <T> escalate(ringing: MutableList<T>, queue: MutableCollection<T>, announced: MutableSet<Int>, idOf: (T) -> Int): List<T> {
        val toRing = ringing.toList()
        val ids = toRing.map(idOf).toSet()
        ringing.clear()
        queue.removeAll { idOf(it) in ids }
        announced.removeAll(ids)
        return toRing
    }
}

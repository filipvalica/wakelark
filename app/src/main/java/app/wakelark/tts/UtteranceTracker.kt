package app.wakelark.tts

/**
 * Which queued utterance ends a spoken reply. The engine speaks a streamed reply sentence by
 * sentence; "done" fires when the last queued sentence finishes, once the stream says it is over.
 * Pure bookkeeping, kept apart from the Android engine so the edge cases have table tests.
 *
 * v48 audit L2: the ids used to survive across turns, so after a barge-in the next reply's
 * sentences were measured against a stale id and "done" never fired. [reset] clears them when a
 * reply starts or is stopped. H4: an utterance the engine rejects is taken back with [rejected]
 * so the end of the reply does not wait for it.
 */
class UtteranceTracker {
    private var lastQueued: String? = null
    private var lastCompleted: String? = null
    private var finalId: String? = null

    @Synchronized fun queued(id: String) { lastQueued = id }

    /** The engine refused [id]; [newLast] is the last sentence still waiting (null when none). */
    @Synchronized fun rejected(id: String, newLast: String?) { if (lastQueued == id) lastQueued = newLast }

    /** A single utterance whose own end is the end of the speech (speak, not speakQueued). */
    @Synchronized fun setFinal(id: String?) { finalId = id }

    /** The stream is over: true when "done" should fire now, else the last queued sentence is armed to fire it. */
    @Synchronized fun markStreamComplete(): Boolean {
        val last = lastQueued
        return if (last == null || last == lastCompleted) true else { finalId = last; false }
    }

    /** [id] finished playing. True when it was the armed last one. */
    @Synchronized fun completed(id: String?): Boolean {
        lastCompleted = id
        return if (id != null && id == finalId) { finalId = null; true } else false
    }

    /** [id] failed. Same shape as [completed], but a null id matches a null final like the engine always did. */
    @Synchronized fun failed(id: String?): Boolean {
        lastCompleted = id
        return if (id == finalId) { finalId = null; true } else false
    }

    @Synchronized fun reset() { lastQueued = null; lastCompleted = null; finalId = null }

    /** Only the armed final id is cleared (a barge-in), the rest is left for [reset]. */
    @Synchronized fun clearFinal() { finalId = null }
}

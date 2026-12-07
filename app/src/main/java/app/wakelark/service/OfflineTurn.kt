package app.wakelark.service

import app.wakelark.api.ApiErrorKind

/**
 * A turn that could not reach the server is held and sent when the link is back (v62). Phone-only commands never get here:
 * they run before any network call. One slot; words that come while it is full are joined, as TypedTurn.queue does.
 */
object OfflineTurn {
    /** How long a held turn waits before it is dropped. */
    const val EXPIRY_MS = 10 * 60 * 1000L
    const val HOLD_LINE = "No connection. I'll send that when I'm back online."
    const val EXPIRED_LINE = "I couldn't send your last message, the server was out of reach."

    /** [id] is the x-turn-id, reused on the send so the bridge replays a turn that did arrive instead of running it twice. */
    class Held(val text: String, val id: String, val atMs: Long, val photos: List<ByteArray> = emptyList())

    /** The server was out of reach (not an HTTP error from a server that answered). A timeout counts when the health ping fails too. */
    fun holds(kind: ApiErrorKind, healthFailing: Boolean): Boolean =
        kind == ApiErrorKind.NETWORK || (kind == ApiErrorKind.TIMEOUT && healthFailing)

    fun expired(heldAtMs: Long, nowMs: Long): Boolean = nowMs - heldAtMs >= EXPIRY_MS

    /** The new turn joins the one waiting (new id: the pair is a different request); with none waiting it is kept as is. */
    fun merge(waiting: Held?, next: Held): Held =
        if (waiting == null) next
        else Held(TypedTurn.queue(waiting.text, next.text) ?: next.text, next.id, waiting.atMs, waiting.photos + next.photos)

    /** True when the held turn may go now: the link is healthy and nothing else is running. Check [expired] first. */
    fun mayResend(linkHealthy: Boolean, busy: Boolean): Boolean = linkHealthy && !busy
}

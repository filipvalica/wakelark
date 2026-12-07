package app.wakelark.texts

/**
 * What the phone tells the server about incoming messages, when Settings, "Share incoming
 * messages with the assistant", is set to "Always share" (v40; off by default, and "When I
 * ask" keeps them on the phone instead, texts/LocalInbox). Pure Kotlin so
 * the one rule that matters is tested: with sharing off, there is nothing to send.
 *
 * Why it exists (2026-10-28 20:28, approved 23:25): the app announced texts on its own and
 * the assistant never saw them, so after the wrong message was announced (20:25) it could
 * neither check what happened nor answer "what did Sam say?". Each message goes once, at
 * arrival, then one small status per thing the app did with it; the server joins them by [id].
 */
object InboxReport {
    /** Longest message text sent; the server caps it again. */
    const val MAX_TEXT = 2000

    /**
     * Stable per message and free of content: the same message seen twice gets the same
     * id, so a status joins its arrival. Same parts as the seen-list in MessageListener.
     */
    fun id(t: TextReplyFlow.IncomingText): String =
        "${Integer.toHexString(t.key.hashCode())}-${Integer.toHexString(t.body.hashCode())}-${t.sentAt}"

    /** The arrival, or null when sharing is off. */
    fun arrival(sharing: Boolean, t: TextReplyFlow.IncomingText): Map<String, Any?>? {
        if (!sharing) return null
        return mapOf(
            "kind" to "message",
            "id" to id(t),
            "sender" to t.sender,
            "app" to t.app,
            "group" to t.group,
            "text" to t.body.take(MAX_TEXT),
            "sent_at" to t.sentAt,
        )
    }

    /** What the app did with it, or null when sharing is off. Carries no content. */
    fun status(sharing: Boolean, t: TextReplyFlow.IncomingText, outcome: TextReplyFlow.Outcome): Map<String, Any?>? {
        if (!sharing) return null
        return mapOf("kind" to "status", "id" to id(t), "status" to outcome.wire)
    }

    /**
     * Whether "Clear message history" should also ask the server to delete its copy: when
     * sharing is on, or was ever on (turning it off later does not delete what was sent).
     */
    fun clearOnServer(sharing: Boolean, everShared: Boolean) = sharing || everShared
}

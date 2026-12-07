package app.wakelark.texts

/**
 * Whether the last message of a notification is the user's own reply echoing back. Pure Kotlin.
 *
 * Only a sender that matches the phone owner counts: the style's own user (by name or key), or
 * exactly "You" / "Me". A sender that is missing or blank is NOT an echo: some apps post a real
 * incoming message with no sender name, and dropping it silently lost it. Own replies sent
 * through the assistant are caught separately by the sent-body check in MessageListener.Hub.
 */
object OwnMessage {
    fun isEcho(sender: String?, senderKey: String?, selfName: String?, selfKey: String?): Boolean {
        val who = sender?.trim().orEmpty()
        if (!senderKey.isNullOrBlank() && senderKey == selfKey) return true
        if (who.isEmpty()) return false
        if (!selfName.isNullOrBlank() && who == selfName.trim()) return true
        return who.equals("You", true) || who.equals("Me", true)
    }
}

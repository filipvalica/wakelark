package app.wakelark.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Represents a single message in the chat list.
 * @param text The message text content.
 * @param isUser true for user messages (right-aligned), false for the assistant messages (left-aligned).
 * @param timestamp Unix epoch millis when the message was created.
 * @param images content URIs of photos sent with the message, shown as tappable thumbnails.
 * @param fromTexts part of a message or call exchange (announcement, read-out, reply, a new
 *   text, "Calling Natalie"), so Settings "Clear message history" can remove it and leave the
 *   rest of the chat, and camera mode's look context leaves it out (2026-10-29: these lines
 *   hold message bodies and contact names, which stay on the phone).
 * @param audio a server-side audio path played by the chat's player card (ui/ChatAudio.kt).
 */
data class ChatMessage(
    val text: String,
    val isUser: Boolean,
    val timestamp: Long = System.currentTimeMillis(),
    val isError: Boolean = false,
    val images: List<String> = emptyList(),
    val fromTexts: Boolean = false,
    /** An audio file the assistant handed over ([[audio: <path>]], v67): shown as a player card. The path is on the server. */
    val audio: String? = null,
    /** A /part approval card ([[part: <image> | <url>]], v71): the render's server path or URL, shown inline with a View 3D button. */
    val partImage: String? = null,
    /** The viewer URL the card's View 3D button opens (null: no button). */
    val modelUrl: String? = null,
) {
    val formattedTime: String
        get() = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))
}

/**
 * The chat lines a camera look may carry as context (VoiceService.lookContext): the last [n]
 * lines that are not message or call lines, as "user: " / "assistant: " text. Pure for tests.
 */
fun lookContextOf(messages: List<ChatMessage>, n: Int = 6): String = messages.filterNot { it.fromTexts }.takeLast(n)
    .joinToString("\n") { m -> (if (m.isUser) "user: " else "assistant: ") + m.text.take(300) }

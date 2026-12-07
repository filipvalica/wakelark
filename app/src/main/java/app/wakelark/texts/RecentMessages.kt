package app.wakelark.texts

import org.json.JSONArray
import org.json.JSONObject

/**
 * The messages the phone keeps for Settings "When I ask" (approved 2026-10-29): the last 24 h
 * of incoming messages with what the app did with each, held on the phone so a question
 * about them can be answered without the server ever storing them. Pure Kotlin (time is
 * passed in) so pruning, the caps and what gets attached are tested; texts/LocalInbox
 * loads and saves it.
 */
object RecentMessages {
    /** At most this old, by when the phone received it. Same window as the server's stored copy. */
    const val WINDOW_MS = 24 * 60 * 60_000L
    /** Kept at most: a busy group chat must not grow app storage without bound. */
    const val MAX_KEPT = 100
    /** Attached to one turn at most, newest first; the server's note shows the same number. */
    const val MAX_ATTACHED = 10

    data class Kept(
        /** InboxReport.id: same message, same id, so an outcome finds its message. */
        val id: String,
        val sender: String,
        val app: String,
        val group: String?,
        val text: String,
        /** When the sender sent it, 0 when the messaging app did not say. */
        val sentAt: Long,
        /** When the phone received it; this is what the 24 h window counts from. */
        val receivedAt: Long,
        /** TextReplyFlow.Outcome wire names, in order, no repeats. */
        val outcomes: List<String> = emptyList(),
    )

    fun of(t: TextReplyFlow.IncomingText, now: Long) = Kept(
        InboxReport.id(t), t.sender, t.app, t.group, t.body.take(InboxReport.MAX_TEXT), t.sentAt, now)

    /**
     * Only the window. A receivedAt up to a day ahead (the clock was moved back) is kept, not
     * lost; further ahead is a broken entry that would otherwise never age out.
     */
    fun prune(list: List<Kept>, now: Long): List<Kept> =
        list.filter { it.receivedAt in (now - WINDOW_MS)..(now + WINDOW_MS) }

    /** Prune, replace a message seen again, append, and keep the newest [MAX_KEPT]. */
    fun add(list: List<Kept>, k: Kept, now: Long): List<Kept> =
        (prune(list, now).filter { it.id != k.id } + k).takeLast(MAX_KEPT)

    fun withOutcome(list: List<Kept>, id: String, wire: String): List<Kept> =
        list.map { if (it.id == id && wire !in it.outcomes) it.copy(outcomes = it.outcomes + wire) else it }

    /**
     * What goes with a question: the window, newest first, at most [MAX_ATTACHED]. With a
     * [sender] named in the question, only theirs; when they sent nothing in the window, all
     * of them, so the assistant can say "nothing from Sam, but Alex wrote".
     */
    fun select(list: List<Kept>, now: Long, sender: String? = null): List<Kept> {
        val recent = prune(list, now).sortedByDescending { it.receivedAt }
        val theirs = sender?.let { s -> recent.filter { it.sender.equals(s, ignoreCase = true) } }.orEmpty()
        return (theirs.ifEmpty { recent }).take(MAX_ATTACHED)
    }

    /**
     * The messages for a [words] request from the assistant: those from a sender named in it
     * ([senderOf]), else those whose text holds a word of it, else (no words) the newest. Same window and cap as [select].
     */
    fun find(list: List<Kept>, now: Long, words: String, senderOf: (String) -> String?): List<Kept> {
        val w = words.lowercase().split(Regex("[^\\p{L}\\p{N}']+")).filter { it.length >= 3 && it !in FILLER }
        senderOf(words)?.let { return select(list, now, it).filter { k -> k.sender.equals(it, ignoreCase = true) } }
        if (w.isEmpty()) return select(list, now)
        return prune(list, now).sortedByDescending { it.receivedAt }.filter { k -> w.any { k.text.contains(it, ignoreCase = true) } }.take(MAX_ATTACHED)
    }
    private val FILLER = setOf("from", "the", "and", "for", "about", "with", "messages", "message", "text", "texts", "new", "latest", "recent")

    /** One message as the bridge reads it (voice-bridge.py asked_messages_note). */
    fun wire(k: Kept): JSONObject = JSONObject()
        .put("sender", k.sender)
        .put("app", k.app)
        .put("group", k.group ?: JSONObject.NULL)
        .put("text", k.text)
        .put("sent_at", k.sentAt)
        .put("received_at", k.receivedAt)
        .put("status", JSONArray(k.outcomes))

    fun toJson(list: List<Kept>): String = JSONArray().apply {
        list.forEach { k ->
            put(JSONObject().put("id", k.id).put("sender", k.sender).put("app", k.app).put("group", k.group ?: JSONObject.NULL)
                .put("text", k.text).put("sent_at", k.sentAt).put("received_at", k.receivedAt).put("outcomes", JSONArray(k.outcomes)))
        }
    }.toString()

    /** Tolerant: a damaged entry is skipped and an unreadable store reads as empty, never a crash. */
    fun fromJson(s: String?): List<Kept> {
        if (s.isNullOrBlank()) return emptyList()
        val arr = try { JSONArray(s) } catch (_: Exception) { return emptyList() }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id")
            val text = o.optString("text")
            if (id.isEmpty() || text.isEmpty()) return@mapNotNull null
            val outs = o.optJSONArray("outcomes")
            Kept(id, o.optString("sender"), o.optString("app"), if (o.isNull("group")) null else o.optString("group"),
                text, o.optLong("sent_at"), o.optLong("received_at"),
                if (outs == null) emptyList() else (0 until outs.length()).map { outs.optString(it) }.filter { it.isNotEmpty() })
        }
    }
}

package app.wakelark.texts

import android.content.Context
import app.wakelark.settings.AssistantName
import app.wakelark.settings.MessageSharing
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger
import org.json.JSONArray

/**
 * Settings "When I ask" (approved 2026-10-29): incoming messages stay on the phone, and only a
 * question about them (MessageQuestion) carries the matching ones to the server, with that one
 * turn, in the request field [FIELD]. The bridge shows them to the assistant and never stores
 * them. Kept in SettingsManager's encrypted prefs (RecentMessages: 24 h, pruned on every write
 * and read), so they survive a service restart; "Clear message history" empties it.
 *
 * Does nothing in the other two modes. Logs counts only, never content or sender: the debug
 * log can be uploaded to the server.
 */
object LocalInbox {
    private const val TAG = "LocalInbox"
    /** voice-bridge.py ASKED_FIELD. */
    const val FIELD = "phone_messages"
    private val lock = Any()

    /** An incoming message that passed MessageListener's seen and own-echo checks. */
    fun message(context: Context, t: TextReplyFlow.IncomingText) {
        val s = SettingsManager.getInstance(context)
        if (s.getMessageSharing() != MessageSharing.ASK) return
        synchronized(lock) {
            val now = System.currentTimeMillis()
            save(s, RecentMessages.add(load(s), RecentMessages.of(t, now), now))
        }
    }

    /** What the app did with it (TextReplyFlow.onOutcome), so the assistant can check an announcement. */
    fun status(context: Context, t: TextReplyFlow.IncomingText, outcome: TextReplyFlow.Outcome) {
        val s = SettingsManager.getInstance(context)
        if (s.getMessageSharing() != MessageSharing.ASK) return
        synchronized(lock) {
            val now = System.currentTimeMillis()
            save(s, RecentMessages.withOutcome(RecentMessages.prune(load(s), now), InboxReport.id(t), outcome.wire))
        }
    }

    /** "Clear message history", and leaving "When I ask": nothing kept for a mode that is off. */
    fun clear(context: Context) {
        synchronized(lock) { SettingsManager.getInstance(context).setRecentMessages(null) }
    }

    /**
     * The messages to send with [utterance], or null to send none: not in "When I ask", a
     * photo turn (a question about the photo), or not a question about messages. An empty
     * array is sent on purpose when it is one and nothing is kept, so the assistant says so
     * rather than guessing.
     */
    fun attachment(context: Context, utterance: String, hasImages: Boolean): JSONArray? {
        val s = SettingsManager.getInstance(context)
        if (s.getMessageSharing() != MessageSharing.ASK || hasImages) return null
        val now = System.currentTimeMillis()
        val kept = synchronized(lock) {
            val all = load(s)
            RecentMessages.prune(all, now).also { if (it.size != all.size) save(s, it) }
        }
        val asked = AssistantName.forParsing(utterance, AssistantName.current, trailing = false)
        val senders = kept.map { it.sender }.filter { it.isNotBlank() }.distinct()
        if (!MessageQuestion.isAboutMessages(asked, senders)) return null
        val picked = RecentMessages.select(kept, now, MessageQuestion.senderIn(asked, senders))
        AppLogger.i(TAG, "attaching ${picked.size} of ${kept.size} kept messages to this question")
        return JSONArray().apply { picked.forEach { put(RecentMessages.wire(it)) } }
    }

    /** What the assistant asked for with [[do: get messages <words>]]: the same kept messages and window as [attachment]. */
    fun find(context: Context, words: String): List<RecentMessages.Kept> {
        val s = SettingsManager.getInstance(context)
        val now = System.currentTimeMillis()
        val kept = synchronized(lock) { RecentMessages.prune(load(s), now) }
        val senders = kept.map { it.sender }.filter { it.isNotBlank() }.distinct()
        return RecentMessages.find(kept, now, words) { MessageQuestion.senderIn(it, senders) }
    }

    private fun load(s: SettingsManager) = RecentMessages.fromJson(s.getRecentMessages())

    private fun save(s: SettingsManager, list: List<RecentMessages.Kept>) =
        s.setRecentMessages(if (list.isEmpty()) null else RecentMessages.toJson(list))
}

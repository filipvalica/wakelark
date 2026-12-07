package app.wakelark.texts

import android.content.Context
import java.text.DateFormat
import java.util.Date

/**
 * "Mute messages for 30 minutes" and "unmute messages" (v54 round 2, voice command, no settings row). Since v62 one
 * conversation can be muted alone ("mute this chat for an hour", "mute Sam for 30 minutes", "unmute Sam", "what's
 * muted"): its messages are kept but never announced or offered; see [Chat] and [muted].
 * While muted, incoming messages are kept (they stay unread for "read my texts") and are not announced.
 * The state is one stored time; the status is shown on the header line and in the Messages settings
 * summary while it lasts. [parse] and the wording are pure and tested; the object keeps the time.
 */
object MessageMute {
    sealed class Command {
        data class Mute(val ms: Long) : Command()
        object Unmute : Command()
        /** [name] null = "this chat", the conversation last announced. */
        data class MuteChat(val name: String?, val ms: Long) : Command()
        data class UnmuteChat(val name: String?) : Command()
        object WhatsMuted : Command()
    }

    /** A muted conversation: [label] as shown and said, [untilMs] when it ends by itself. */
    data class Chat(val label: String, val untilMs: Long)

    const val MAX_MS = 24 * 60 * 60_000L

    private val NUMBERS = mapOf(
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8,
        "nine" to 9, "ten" to 10, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty five" to 45, "forty-five" to 45, "forty" to 40,
        "fifty" to 50, "sixty" to 60, "ninety" to 90,
    )
    private val THING = "(?:my |the |all |incoming )?(?:messages|message|texts|text messages|text|notifications)"
    private val MUTE = Regex("^(?:please )?(?:mute|silence|pause|snooze|hold) $THING(?: for| over)? (.+)$")
    private val UNMUTE = Regex("^(?:please )?(?:unmute|resume|turn on|turn back on|start reading) $THING(?: again| back on)?$|^(?:please )?turn $THING back on$|^(?:please )?unmute$")
    private val AMOUNT = Regex("^(half an|half a|an|a|\\d+(?:\\.\\d+)?|[a-z-]+(?: [a-z]+)?)\\s*(minutes?|mins?|hours?|hrs?)$")

    /** The command in [said], or null when it is not about muting messages. */
    fun parse(said: String): Command? {
        val s = said.lowercase().replace(Regex("[,!?]|\\.(?!\\d)"), " ").trim().replace(Regex("\\s+"), " ")
            .removePrefix("hey isaac ").removePrefix("isaac ")
        if (UNMUTE.matches(s)) return Command.Unmute
        MUTE.matchEntire(s)?.let { m -> amountMs(m.groupValues[1])?.let { return Command.Mute(it) } }
        return parseChat(s)
    }

    /** "an hour", "30 minutes", "half an hour" as ms (at most a day), or null. */
    private fun amountMs(said: String): Long? {
        val a = AMOUNT.matchEntire(said.trim()) ?: return null
        val unit = if (a.groupValues[2].startsWith("h")) 60 else 1
        val q = a.groupValues[1]
        val minutes = when {
            q == "half an" || q == "half a" -> if (unit == 60) 30.0 else return null
            q.firstOrNull()?.isDigit() == true -> q.toDouble() * unit
            else -> (NUMBERS[q] ?: return null).toDouble() * unit
        }
        if (minutes < 1.0) return null
        return (minutes * 60_000L).toLong().coerceAtMost(MAX_MS)
    }

    const val DEFAULT_CHAT_MS = 60 * 60_000L
    private val THIS_CHAT = "(?:this|that|the current|the last) (?:group )?(?:chat|conversation|group|thread)"
    private val MUTE_CHAT = Regex("^(?:please )?(?:mute|silence|snooze) (?:($THIS_CHAT)|(?:the )?(?:messages from |texts from |chat with )?(.+?)(?: ((?:group )?(?:chat|conversation|thread)))?)(?: for (.+))?$")
    private val UNMUTE_CHAT = Regex("^(?:please )?unmute (?:($THIS_CHAT)|(?:the )?(?:messages from |texts from |chat with )?(.+?)(?: (?:group )?(?:chat|conversation|thread))?)$")
    private val WHATS_MUTED = Regex("^(?:what(?:'s| is| are)|which (?:chats|conversations|groups) are|list) (?:the )?(?:chats |conversations |groups )?(?:currently |now )?muted(?: right now)?$|^what chats are muted$")
    /** A name made only of these is something else (the music, the phone, it), never a conversation. */
    private val NOT_A_CHAT = setOf("it", "that", "this", "everything", "all", "volume", "sound", "sounds", "music", "audio", "phone", "ringer", "mic",
        "microphone", "speaker", "notifications", "notification", "messages", "message", "texts", "text", "call", "calls", "alarm", "alarms",
        "timer", "timers", "tv", "video", "radio", "podcast", "me", "myself", "yourself", "you", "isaac", "the", "my", "a", "an", "app", "apps")

    private fun parseChat(s: String): Command? {
        if (WHATS_MUTED.matches(s)) return Command.WhatsMuted
        UNMUTE_CHAT.matchEntire(s)?.let { m ->
            if (m.groupValues[1].isNotEmpty()) return Command.UnmuteChat(null)
            return chatName(m.groupValues[2])?.let { Command.UnmuteChat(it) }
        }
        val m = MUTE_CHAT.matchEntire(s) ?: return null
        val ms = if (m.groupValues[4].isEmpty()) DEFAULT_CHAT_MS else amountMs(m.groupValues[4]) ?: return null
        if (m.groupValues[1].isNotEmpty()) return Command.MuteChat(null, ms)
        // A bare "mute <word>" is too often the music, the game or a person in the room: a name needs "for ..." or "chat".
        if (m.groupValues[3].isEmpty() && m.groupValues[4].isEmpty()) return null
        return chatName(m.groupValues[2])?.let { Command.MuteChat(it, ms) }
    }

    private fun chatName(raw: String): String? {
        val words = raw.trim().split(' ').filter { it.isNotEmpty() }
        return if (words.isEmpty() || words.size > 4 || words.all { it in NOT_A_CHAT }) null else words.joinToString(" ")
    }

    /** "Muted until 3:15 PM", or null when not muted. */
    fun statusLine(untilMs: Long, nowMs: Long, fmt: (Long) -> String = ::clock): String? =
        if (untilMs > nowMs) "Messages muted until ${fmt(untilMs)}" else null

    fun spoken(ms: Long): String {
        val min = ((ms + 59_999L) / 60_000L).toInt()
        return when {
            min % 60 == 0 && min >= 60 -> "${min / 60} ${if (min == 60) "hour" else "hours"}"
            else -> "$min ${if (min == 1) "minute" else "minutes"}"
        }
    }

    // ── one conversation ───────────────────────────────────────

    private fun norm(x: String) = x.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** The conversation a message belongs to, as it is named aloud: the group title, else the sender. */
    fun chatName(t: TextReplyFlow.IncomingText): String = (t.group?.takeIf { it.isNotBlank() } ?: t.sender).trim()

    /**
     * A spoken [label] and a conversation [name] are the same chat when one holds the other as whole words
     * ("tournament" in "Tournament chat", "Sam" in "Sam Smith"). Three letters at least, so "a" never matches.
     */
    fun sameChat(label: String, name: String): Boolean {
        val a = " ${norm(label)} "
        val b = " ${norm(name)} "
        return a.trim().length >= 3 && b.trim().length >= 3 && (b.contains(a) || a.contains(b))
    }

    /** The mutes still running at [nowMs]. */
    fun active(list: List<Chat>, nowMs: Long): List<Chat> = list.filter { it.untilMs > nowMs }

    fun muted(list: List<Chat>, name: String, nowMs: Long): Boolean = active(list, nowMs).any { sameChat(it.label, name) }

    /** [list] with [label] muted until [untilMs]; a mute of the same chat is replaced, expired ones dropped. */
    fun withChat(list: List<Chat>, label: String, untilMs: Long, nowMs: Long): List<Chat> =
        active(list, nowMs).filterNot { sameChat(it.label, label) } + Chat(label, untilMs)

    fun withoutChat(list: List<Chat>, label: String): List<Chat> = list.filterNot { sameChat(it.label, label) }

    fun encode(list: List<Chat>): String = list.joinToString("\n") { "${it.untilMs}\t${it.label.replace('\n', ' ').replace('\t', ' ')}" }

    fun decode(stored: String?): List<Chat> = stored.orEmpty().split('\n').mapNotNull { line ->
        val p = line.split('\t', limit = 2)
        val until = p.getOrNull(0)?.toLongOrNull()
        if (p.size == 2 && until != null && p[1].isNotBlank()) Chat(p[1], until) else null
    }

    fun chatMuteReply(label: String, ms: Long) = "Muted ${label.replaceFirstChar { it.uppercase() }} for ${spoken(ms)}."
    fun chatUnmuteReply(label: String) = "Unmuted ${label.replaceFirstChar { it.uppercase() }}."
    fun chatNotMutedReply(label: String) = "${label.replaceFirstChar { it.uppercase() }} was not muted."
    const val NO_CHAT_YET_REPLY = "I have not read you a message yet. Say mute, then the name."

    /** "Muted: Sam for 20 more minutes, Tournament chat for 1 hour more." or "No chats are muted." */
    fun whatsMutedReply(list: List<Chat>, nowMs: Long): String {
        val on = active(list, nowMs)
        if (on.isEmpty()) return "No chats are muted."
        return "Muted: " + on.joinToString(", ") { "${it.label} for ${spoken(it.untilMs - nowMs)} more" } + "."
    }

    fun muteReply(ms: Long, until: String) = "Messages muted for ${spoken(ms)}, until $until. Say unmute messages to hear them sooner."
    const val UNMUTE_REPLY = "Messages unmuted."
    const val NOT_MUTED_REPLY = "Messages were not muted."

    private fun clock(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))

    // ── the stored time ────────────────────────────────────────
    private const val PREFS = "message_mute"
    private const val KEY = "until_ms"
    @Volatile private var until = 0L
    @Volatile private var loaded = false

    private fun load(context: Context) {
        if (loaded) return
        until = try { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY, 0L) } catch (_: Exception) { 0L }
        loaded = true
    }

    fun untilMs(context: Context): Long { load(context); return until }

    fun isMuted(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean = untilMs(context) > nowMs

    // Muted conversations: one string of "until<TAB>label" lines, so a service restart keeps them.
    private const val CHATS_KEY = "chats"
    @Volatile private var chats: List<Chat>? = null

    fun chats(context: Context, nowMs: Long = System.currentTimeMillis()): List<Chat> {
        val all = chats ?: decode(try { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(CHATS_KEY, null) } catch (_: Exception) { null }).also { chats = it }
        return active(all, nowMs)
    }

    private fun saveChats(context: Context, list: List<Chat>) {
        chats = list
        try { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(CHATS_KEY, encode(list)).apply() } catch (_: Exception) { }
    }

    fun muteChat(context: Context, label: String, untilMs: Long, nowMs: Long = System.currentTimeMillis()) =
        saveChats(context, withChat(chats(context, nowMs), label, untilMs, nowMs))

    /** True when [label] was muted. */
    fun unmuteChat(context: Context, label: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val before = chats(context, nowMs)
        val after = withoutChat(before, label)
        if (after.size != before.size) saveChats(context, after)
        return after.size != before.size
    }

    fun clearChats(context: Context) = saveChats(context, emptyList())

    fun chatMuted(context: Context, t: TextReplyFlow.IncomingText, nowMs: Long = System.currentTimeMillis()): Boolean =
        muted(chats(context, nowMs), chatName(t), nowMs)

    fun set(context: Context, untilMs: Long) {
        load(context)
        until = untilMs
        try { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY, untilMs).apply() } catch (_: Exception) { }
    }

    fun status(context: Context, nowMs: Long = System.currentTimeMillis()): String? = statusLine(untilMs(context), nowMs)
}

package app.wakelark.commands

import app.wakelark.calls.CallFlow
import app.wakelark.texts.RecentMessages
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The assistant reads phone-only data by asking for it: `[[do: get contacts sam]]` or `[[do: get messages from sam]]`.
 * The phone finds at most [MAX_ROWS] matches and sends them as a new turn in the `x-phone-data` header
 * ([header]); nothing leaves unless the privacy group is on. A reply to that turn may not ask again.
 * Pure Kotlin; VoiceService does the Android side. Rows hold numbers and message text: never log them.
 */
object PhoneData {
    const val MAX_ROWS = 10
    const val MAX_ROW_CHARS = 160
    const val HEADER = "x-phone-data"
    /** The text of the turn that carries the data. */
    const val TURN_TEXT = "(phone data for the last request)"
    const val IGNORED_LOG = "phone data: second request ignored"

    enum class Group(val word: String, val noun: String) { CONTACTS("contacts", "contact"), MESSAGES("messages", "message") }
    data class Request(val group: Group, val words: String)

    private val GET = Regex("^get (contacts|messages)(?:\\s+(.*))?$", RegexOption.IGNORE_CASE)

    fun parse(phrase: String): Request? {
        val m = GET.matchEntire(phrase.trim()) ?: return null
        val group = Group.entries.first { it.word == m.groupValues[1].lowercase() }
        return Request(group, m.groupValues[2].trim())
    }

    fun offLine(g: Group) = "${g.word.replaceFirstChar { it.uppercase() }} aren't shared with the assistant. You can turn that on in Settings, Privacy."

    fun chatLine(g: Group, n: Int) = when (n) {
        0 -> "Shared no ${g.word} with the assistant."
        1 -> "Shared 1 ${g.noun} with the assistant."
        else -> "Shared $n ${g.word} with the assistant."
    }

    /** The log line for a sent turn: a count only. */
    fun sentLog(g: Group, rows: Int) = "Phone data sent: ${g.word} rows=$rows"
    fun offLog(g: Group) = "Phone data not shared: ${g.word}"

    /** One hop: a reply to a phone-data turn keeps its other commands; every `get` is dropped. Returns (kept, ignored count). */
    fun afterOneHop(directives: List<String>): Pair<List<String>, Int> =
        directives.partition { parse(it) == null }.let { it.first to it.second.size }

    private fun cap(s: String) = s.replace(Regex("\\s+"), " ").trim().take(MAX_ROW_CHARS)

    /** Base64 (URL-safe alphabet) of the contract's JSON; rows beyond [MAX_ROWS] dropped, each cut to [MAX_ROW_CHARS]. */
    fun header(g: Group, query: String, rows: List<String>): String {
        val json = JSONObject().put("group", g.word).put("query", query)
            .put("rows", JSONArray(rows.take(MAX_ROWS).map(::cap))).toString()
        return java.util.Base64.getUrlEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))
    }

    /** "Sam Lee, mobile 713 555 0123, home 555 ...": one row per contact, found by the same matcher as "call Sam"
     * but keeping the near matches too ("sam" also lists Samantha, after Sam). No words, no rows. */
    fun contactRows(query: String, all: List<CallFlow.Candidate>): List<String> =
        CallFlow.ranked(query, all).groupBy { it.contactId }.values.take(MAX_ROWS).map { nums ->
            cap(nums.first().name + nums.joinToString("") { ", ${it.type.spoken.ifEmpty { "other" }} ${it.number}" })
        }

    /** "Sam (WhatsApp, 14:05): text", newest first, from the messages kept for "When I ask". */
    fun messageRows(list: List<RecentMessages.Kept>, zone: ZoneId): List<String> {
        val fmt = DateTimeFormatter.ofPattern("HH:mm").withZone(zone)
        return list.take(MAX_ROWS).map { k ->
            val where = listOfNotNull(k.group?.takeIf { it.isNotBlank() }, k.app.takeIf { it.isNotBlank() }).joinToString(", ")
            cap("${k.sender} (${if (where.isEmpty()) "" else "$where, "}${fmt.format(Instant.ofEpochMilli(k.receivedAt))}): ${k.text}")
        }
    }
}

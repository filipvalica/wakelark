package app.wakelark.alerts

import app.wakelark.util.SpokenText

import org.json.JSONArray
import org.json.JSONObject

/**
 * Alerts from the server: what the computer's
 * own scripts used to send by Telegram. The server serves what the phone has not confirmed
 * (GET /v1/alerts); the phone shows each one, keeps a week of them for the Alerts screen and
 * reads a fresh one aloud only on a private device. A question carries its answers as buttons.
 * Pure: the rules here are table-tested.
 */
data class Alert(
    val id: String,
    val ts: Long,             // seconds
    val text: String,
    val source: String = "",
    val qid: String? = null,
    val options: List<String> = emptyList(),
    val answered: String? = null,
) {
    val isQuestion get() = qid != null && options.isNotEmpty()
    val open get() = isQuestion && answered == null

    fun toJson(): JSONObject = JSONObject().put("id", id).put("ts", ts).put("text", text).put("source", source)
        .put("qid", qid ?: JSONObject.NULL).put("options", JSONArray(options)).put("answered", answered ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject): Alert? {
            val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
            val text = o.optString("text").trim().takeIf { it.isNotEmpty() } ?: return null
            val opts = o.optJSONArray("options")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } } ?: emptyList()
            return Alert(id, o.optLong("ts"), text, o.optString("source"),
                o.optString("qid").takeIf { !o.isNull("qid") && it.isNotBlank() }, opts,
                o.optString("answered").takeIf { !o.isNull("answered") && it.isNotBlank() })
        }

        fun listFromJson(s: String?): List<Alert> = try {
            val a = JSONArray(s ?: "[]")
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::fromJson) }
        } catch (e: Exception) { emptyList() }

        fun listToJson(list: List<Alert>): String = JSONArray(list.map { it.toJson() }).toString()
    }
}

object Alerts {
    const val KEEP_S = 7 * 24 * 3600L
    const val MAX_KEPT = 300
    /** Read aloud only when it arrives within this of being written: a backlog after a dead spell is not news. */
    const val FRESH_S = 15 * 60L
    /** No successful check for this long, with the phone itself online, is shown as "server unreachable". */
    const val UNREACHABLE_MS = 10 * 60_000L
    const val SPOKEN_MAX = 300

    /** The kept list after [incoming] arrive: newest first, one per id, a week at most. */
    fun merge(kept: List<Alert>, incoming: List<Alert>, nowS: Long): List<Alert> {
        val byId = LinkedHashMap<String, Alert>()
        (incoming + kept).forEach { a -> byId.putIfAbsent(a.id, a) }
        return byId.values.filter { nowS - it.ts < KEEP_S }.sortedByDescending { it.ts }.take(MAX_KEPT)
    }

    fun fresh(a: Alert, nowS: Long) = nowS - a.ts <= FRESH_S

    fun unreachable(lastOkMs: Long, nowMs: Long, phoneOnline: Boolean) = phoneOnline && lastOkMs > 0 && nowMs - lastOkMs >= UNREACHABLE_MS

    /** Markdown marks and bullets out, one line, capped: what a listener needs. */
    fun forSpeech(text: String): String {
        val plain = text.replace(Regex("[*_`#>]+"), "").replace(Regex("(?m)^\\s*[-•]\\s+"), "").replace(Regex("\\s+"), " ").trim()
        if (plain.length <= SPOKEN_MAX) return plain
        val cut = plain.take(SPOKEN_MAX).substringBeforeLast(' ')
        return "$cut. The rest is on the Alerts screen."
    }

    /** What is read aloud for one alert: its first line; when there is more, where to find it. The chat and the Alerts screen show it whole. Not for questions. */
    fun spoken(text: String, sayRest: Boolean = true): String {
        val lines = text.lines().filter { it.isNotBlank() }
        val first = forSpeech(lines.firstOrNull().orEmpty())
        if (!sayRest || lines.size < 2 || first.endsWith("Alerts screen.")) return first
        return if (first.lastOrNull()?.let { it in ".?!" } == true) "$first The rest is on the Alerts screen." else "${first.trimEnd(':', ';', ',', ' ')}. The rest is on the Alerts screen."
    }

    fun choices(options: List<String>): String = when (options.size) {
        0 -> ""
        1 -> options[0]
        else -> options.dropLast(1).joinToString(", ") + " or " + options.last()
    }

    /** The chat line for one alert: every alert is shown in the chat as it arrives, read aloud or not. */
    fun chatLine(a: Alert): String =
        if (a.open) "Question from the server: ${a.text.trim()} (${choices(a.options)})" else "Alert: ${a.text.trim()}"

    /** A reply typed on an alert's notification, sent to the assistant with the alert it answers. */
    fun replyText(alert: String, reply: String): String = "Reply to the alert \"${forSpeech(alert)}\": ${reply.trim()}"

    /** The open question a typed answer may be for: exactly one, fresh. */
    fun typedQuestion(kept: List<Alert>, nowS: Long): Alert? = kept.filter { it.open && fresh(it, nowS) }.singleOrNull()

    /** What is said for alerts arriving together. Null when none of them is fresh. */
    fun spokenLine(batch: List<Alert>, nowS: Long): String? {
        val news = batch.filter { fresh(it, nowS) }
        if (news.isEmpty()) return null
        if (news.size > 1) return "${news.size} alerts. The first: ${spoken(news.first().text, sayRest = false)} The rest are on the Alerts screen."
        val a = news.first()
        val body = if (a.isQuestion) forSpeech(a.text) else spoken(a.text)  // a question is answered by voice: read it whole
        return if (a.isQuestion) "Question from the server: $body Say ${choices(a.options)}, or answer from the notification." else "Alert: $body"
    }

    /**
     * The question a spoken line just asked, so the next words can answer it by voice (v67). Only when the line read exactly
     * one open question: with several, "skip" could mean any of them.
     */
    fun askedQuestion(batch: List<Alert>, nowS: Long): Alert? = batch.filter { fresh(it, nowS) }.singleOrNull()?.takeIf { it.open }

    private val ANSWER_LEAD = Regex("^(?:(?:hey )?isaac )?(?:(?:ok|okay|please) )*(?:answer|reply|choose|pick|go with|i choose|i pick|the answer is|say)? ?")
    private val ORDINALS = listOf(setOf("first", "the first", "the first one", "first one", "option one", "number one", "one"),
        setOf("second", "the second", "the second one", "second one", "option two", "number two", "two"),
        setOf("third", "the third", "the third one", "third one", "option three", "number three", "three"))

    /**
     * The option the user's whole answer names, or null. An answer starts work that cannot be taken back, so it is never
     * fuzzy: the whole utterance (after "answer", "pick" and "please") must be an option's label or "the first one" and so on.
     */
    fun answerIndex(utterance: String, options: List<String>): Int? {
        fun norm(x: String) = SpokenText.norm(x)
        val s = norm(utterance).replace(ANSWER_LEAD, "").replace(Regex(" please$"), "").trim()
        if (s.isEmpty()) return null
        options.indexOfFirst { norm(it) == s }.takeIf { it >= 0 }?.let { return it }
        return ORDINALS.take(options.size).indexOfFirst { s in it }.takeIf { it >= 0 }
    }

    /** "What are my alerts": today's, newest first, three at most. [latestOnly] ("my last alert"): the newest one alone. */
    fun summary(kept: List<Alert>, nowS: Long, latestOnly: Boolean = false, clock: (Long) -> String): String {
        val today = kept.filter { nowS - it.ts < 12 * 3600L }
        if (today.isEmpty()) return "No alerts in the last 12 hours."
        if (latestOnly) return today.first().let { "At ${clock(it.ts)}, ${spoken(it.text).trimEnd('.')}." }
        val head = if (today.size == 1) "One alert." else "${today.size} alerts in the last 12 hours."
        val read = today.take(3).joinToString(" ") { "At ${clock(it.ts)}, ${spoken(it.text).trimEnd('.')}." }
        val more = if (today.size > 3) " The rest are on the Alerts screen." else ""
        return "$head $read$more"
    }

    // A leading "can you" or "please" is allowed (S23 car test 2026-11-28: "can you tell me about my alerts" went to the assistant).
    private const val ASK_LEAD = "^(?:(?:can|could|would) you |please )?"
    private val ASK = Regex(ASK_LEAD + "(?:(?:what|which) are my|read(?: me)? my|tell me(?: about)? my|any(?: new)?|do i have any(?: new)?|are there any(?: new)?|check my|what(?:'s| is) in my) alerts?(?: please)?$")
    private val ASK_LATEST = Regex(ASK_LEAD + "(?:read(?: me)?|tell me(?: about)?|what(?:'s| is| was)) my (?:most recent|latest|last|newest) alert(?: please)?$")

    fun isAskCommand(utterance: String): Boolean = SpokenText.norm(utterance, digits = false).let { ASK.matches(it) || ASK_LATEST.matches(it) }

    /** "Read me my most recent alert": only the newest is read. */
    fun isLatestAsk(utterance: String): Boolean = ASK_LATEST.matches(SpokenText.norm(utterance, digits = false))
}

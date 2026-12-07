package app.wakelark.state

import app.wakelark.play.AppEntry
import java.security.MessageDigest

/**
 * The phone's state as one JSON document, for the user's own server (`POST /v1/state`): the apps
 * installed with a launcher icon, the ones the assistant may open, the music app, the
 * preferences the assistant answers by, the app version, which phone commands are off, where
 * reminders are kept, and every user setting with its value as Settings shows it, never a
 * secret ([isSecretKey]). The server keeps it in a file and the assistant reads it only when a
 * request needs it, so none of this rides on every turn.
 *
 * Pure: the same input always gives the same text, keys in alphabetical order, so the short
 * [Doc.hash] changes exactly when the state does. The hash is of the document without the
 * hash itself; every turn carries it as `x-state-hash`, and a server holding another one asks
 * for the document again.
 */
object PhoneState {
    const val SCHEMA = 1
    /** The server refuses more than 64 KB; the app stays well under it by dropping the last apps. */
    const val MAX_BYTES = 60_000
    const val MAX_LABEL = 60
    const val MAX_PKG = 80
    const val HASH_CHARS = 12
    const val MAX_SETTINGS = 200
    const val MAX_SETTING_KEY = 40
    const val MAX_SETTING_LABEL = 70
    const val MAX_SETTING_PAGE = 40
    /** The server keeps 80 characters of any string; a longer value would be cut there anyway. */
    const val MAX_SETTING_VALUE = 80
    /** Personality and about-me: the server lifts its 80-character cap for these two keys only. */
    const val MAX_TEXT = 1000
    const val MAX_LIST = 50

    data class Input(
        val appVersion: String,
        val installed: List<AppEntry>,
        val allowedPkgs: Set<String>,
        val musicApp: String,
        val time: String,
        val units: String,
        val writeMode: String,
        val commandsOff: List<String>,
        val reminderDelivery: String,
        /** Every user setting as the Settings screen shows it (state/SettingsSnapshot builds it). Last: older callers and tests omit it. */
        val settings: List<Setting> = emptyList(),
        /** Permission grants by key ([app.wakelark.setup.AppPermissions.grants]). */
        val permissions: Map<String, Boolean> = emptyMap(),
        /** The last few screenshots, camera frames and [[do: ...]] tags the phone ran ([ActionLog.recent]), oldest first. */
        val recentActions: List<Action> = emptyList(),
        val share: Share = Share(),
        /** Alarms and timers are sent only when [Share.alarms]; the lists are read from the phone's timer store either way. */
        val alarms: List<Alarm> = emptyList(),
        val timers: List<Timer> = emptyList(),
        val personality: String = "",
        val aboutMe: String = "",
    )

    /** The privacy groups as the user set them; [messages] is "off", "ask" or "always". */
    data class Share(val actions: Boolean = true, val alarms: Boolean = true, val settings: Boolean = true, val contacts: Boolean = false, val messages: String = "off")

    /** One alarm: 24 h local [time], [date] (yyyy-MM-dd, "" when none), [repeat] ("" or e.g. "weekdays"), [label], [on]. */
    data class Alarm(val time: String, val date: String = "", val repeat: String = "", val label: String = "", val on: Boolean = true)

    /** One timer: its [name] and the epoch second it [ends] (an end time, so the server's copy stays true without a resync). */
    data class Timer(val name: String, val ends: Long)

    /** One thing the phone ran: when, who asked ("user" or "assistant"), what, the words, and whether it worked. */
    data class Action(val at: String, val by: String, val what: String, val text: String, val ok: Boolean? = null)

    /** One setting: a stable [key], its [label] and [page] as the Settings screen words them, and its [value] as shown there. */
    data class Setting(val key: String, val label: String, val page: String, val value: String)

    /** Keys that are never sent: the API token, any password or secret, and the server address. */
    private val SECRET_KEY = Regex("token|password|passwd|secret|credential|api_key|apikey|server_url|server_address|gateway", RegexOption.IGNORE_CASE)

    fun isSecretKey(key: String): Boolean = SECRET_KEY.containsMatchIn(key)

    /**
     * The phone's one timer store (timers/TimerManager) as the two lists the document carries: clock-time alarms (24 h local time and
     * date; they are one-shot, so [Alarm.repeat] is empty and [Alarm.on] true) and everything else that counts down (timers, reminders) by end time.
     */
    fun alarmsAndTimers(all: List<app.wakelark.timers.TimerManager.Timer>, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Pair<List<Alarm>, List<Timer>> {
        val (alarms, rest) = all.sortedBy { it.endsAt }.partition { it.alarm }
        return alarms.map {
            val at = java.time.Instant.ofEpochMilli(it.endsAt).atZone(zone)
            Alarm(at.toLocalTime().withSecond(0).withNano(0).toString(), at.toLocalDate().toString(), "", it.label.orEmpty())
        } to rest.map { Timer(if (it.remind) "reminder: ${it.label}" else it.label ?: "timer ${it.id}", it.endsAt / 1000) }
    }

    /** The settings that go out: no secrets, no blank or repeated key, text capped, in key order. */
    internal fun cleanSettings(list: List<Setting>): List<Setting> = list
        .filter { it.key.isNotBlank() && !isSecretKey(it.key) }
        .map { Setting(it.key.trim().take(MAX_SETTING_KEY), oneLine(it.label, MAX_SETTING_LABEL), oneLine(it.page, MAX_SETTING_PAGE), oneLine(it.value, MAX_SETTING_VALUE)) }
        .distinctBy { it.key }
        .sortedBy { it.key }
        .take(MAX_SETTINGS)

    /** Free text keeps its line breaks, capped at [MAX_TEXT]. */
    private fun text(s: String) = s.trim().take(MAX_TEXT)

    private fun oneLine(s: String, max: Int) = s.replace(Regex("\\s+"), " ").trim().take(max)

    /** [hash] is also inside [body]; [body] is what is sent. */
    data class Doc(val hash: String, val body: String)

    fun build(i: Input): Doc {
        var settings = if (i.share.settings) cleanSettings(i.settings) else emptyList()
        var apps = i.installed
            .filter { it.pkg.isNotBlank() && it.pkg.length <= MAX_PKG }
            // Only the apps the user lets the assistant open are sent: the rest of the launcher
            // list stays on the phone. The music app's label below is still found among all installed.
            .filter { it.pkg in i.allowedPkgs }
            .distinctBy { it.pkg }
            .map { AppEntry(it.label.trim().take(MAX_LABEL), it.pkg) }
            .sortedWith(compareBy({ it.label.lowercase() }, { it.pkg }))
        while (true) {
            val canonical = canonical(i, apps, settings)
            val hash = hash(canonical)
            val body = canonical.dropLast(1) + ",\"hash\":" + quote(hash) + "}"
            if (body.toByteArray(Charsets.UTF_8).size <= MAX_BYTES || (apps.isEmpty() && settings.isEmpty())) return Doc(hash, body)
            // The apps go first: the settings are what the assistant answers questions from.
            if (apps.isNotEmpty()) apps = apps.dropLast(maxOf(1, apps.size / 20)) else settings = settings.dropLast(maxOf(1, settings.size / 20))
        }
    }

    /** The document without its hash, keys in alphabetical order. */
    internal fun canonical(i: Input, apps: List<AppEntry>, settings: List<Setting> = if (i.share.settings) cleanSettings(i.settings) else emptyList()): String {
        val allowed = apps.filter { it.pkg in i.allowedPkgs }
        val musicLabel = (apps.firstOrNull { it.pkg == i.musicApp } ?: i.installed.firstOrNull { it.pkg == i.musicApp })?.label?.trim()?.take(MAX_LABEL) ?: if (i.musicApp.isEmpty()) "Automatic" else i.musicApp
        return buildString {
            append('{')
            if (i.aboutMe.isNotBlank()) append("\"about_me\":").append(quote(text(i.aboutMe))).append(',')
            if (i.share.alarms) append("\"alarms\":").append(i.alarms.take(MAX_LIST).joinToString(",", "[", "]") {
                "{\"date\":${quote(it.date)},\"label\":${quote(oneLine(it.label, MAX_SETTING_LABEL))},\"on\":${it.on},\"repeat\":${quote(it.repeat)},\"time\":${quote(it.time)}}"
            }).append(',')
            append("\"allowed_apps\":").append(appList(allowed))
            append(",\"app_version\":").append(quote(i.appVersion))
            append(",\"apps\":").append(appList(apps))
            append(",\"commands_off\":[").append(i.commandsOff.sorted().joinToString(",") { quote(it) }).append(']')
            append(",\"music_app\":").append(quote(i.musicApp))
            append(",\"music_app_label\":").append(quote(musicLabel))
            append(",\"permissions\":{").append(i.permissions.toSortedMap().entries.joinToString(",") { "${quote(it.key)}:${it.value}" }).append('}')
            if (i.personality.isNotBlank()) append(",\"personality\":").append(quote(text(i.personality)))
            append(",\"prefs\":{\"time\":").append(quote(i.time)).append(",\"units\":").append(quote(i.units)).append('}')
            append(",\"recent_actions\":").append(i.recentActions.joinToString(",", "[", "]") {
                "{\"at\":${quote(it.at)},\"by\":${quote(it.by)},\"ok\":${it.ok ?: "null"},\"text\":${quote(it.text)},\"what\":${quote(it.what)}}"
            })
            append(",\"reminder_delivery\":").append(quote(i.reminderDelivery))
            append(",\"schema\":").append(SCHEMA)
            if (i.share.settings) append(",\"settings\":").append(settings.joinToString(",", "[", "]") {
                "{\"key\":${quote(it.key)},\"label\":${quote(it.label)},\"page\":${quote(it.page)},\"value\":${quote(it.value)}}"
            })
            append(",\"share\":{\"actions\":${i.share.actions},\"alarms\":${i.share.alarms},\"contacts\":${i.share.contacts},\"messages\":${quote(i.share.messages)},\"settings\":${i.share.settings}}")
            if (i.share.alarms) append(",\"timers\":").append(i.timers.take(MAX_LIST).joinToString(",", "[", "]") {
                "{\"ends\":${it.ends},\"name\":${quote(oneLine(it.name, MAX_SETTING_LABEL))}}"
            })
            append(",\"write_mode\":").append(quote(i.writeMode))
            append('}')
        }
    }

    private fun appList(apps: List<AppEntry>) =
        apps.joinToString(",", "[", "]") { "{\"label\":${quote(it.label)},\"pkg\":${quote(it.pkg)}}" }

    fun hash(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(HASH_CHARS)

    internal fun quote(s: String): String = buildString {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }
}

/**
 * When the phone sends its state. A changed hash goes out (a failed send is tried again after
 * 30 s, not at every turn); a request from the server ("stale") or from the assistant
 * (`[[do: refresh phone state]]`) goes out unless one was tried in the last 15 s, so a server
 * that keeps saying stale cannot make the phone send in a loop.
 */
class StatePolicy(private val retryGapMs: Long = 30_000L, private val forceGapMs: Long = 15_000L) {
    private var sentHash: String? = null
    private var lastAttemptAt = Long.MIN_VALUE
    private var lastOk = true

    @Synchronized
    fun shouldSend(hash: String, nowMs: Long, forced: Boolean): Boolean {
        val since = if (lastAttemptAt == Long.MIN_VALUE) Long.MAX_VALUE else nowMs - lastAttemptAt
        return if (forced) since >= forceGapMs else hash != sentHash && (lastOk || since >= retryGapMs)
    }

    @Synchronized
    fun recordAttempt(hash: String, nowMs: Long, ok: Boolean) {
        lastAttemptAt = nowMs
        lastOk = ok
        if (ok) sentHash = hash
    }
}

/** The `[[do: refresh phone state]]` tag, and the words that are the same thing. */
object StateDirective {
    private val REFRESH = Regex("^(?:please )?(?:refresh|resend|update|send) (?:the |my )?(?:phone|app) (?:state|info)$", RegexOption.IGNORE_CASE)
    fun isRefresh(phrase: String): Boolean = REFRESH.matches(phrase.trim().trimEnd('.'))
}

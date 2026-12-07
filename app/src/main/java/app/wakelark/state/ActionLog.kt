package app.wakelark.state

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The last few things the phone ran on its own (a screenshot, a camera frame, any phone command or the assistant's
 * `[[do: ...]]` tag): when, who asked, what, the words, and whether it worked. It rides in the phone state
 * (PhoneState `recent_actions`) so the assistant can say what the phone did and who asked
 * (2026-11-18: a photo arrived and the bridge could not tell the phone's own from the assistant's).
 * In memory, bounded, newest last.
 */
object ActionLog {
    const val MAX = 10
    const val MAX_TEXT = 60
    private val actions = ArrayList<PhoneState.Action>()
    private val clock = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /** [by] is "user" for the user's own words, "assistant" for its tag, "ui" for a tap, "system" for another app. */
    @Synchronized
    fun start(by: String, what: String, text: String, nowMs: Long = System.currentTimeMillis()) {
        val at = clock.format(Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault()))
        actions.add(PhoneState.Action(at, by, what, text.replace(Regex("\\s+"), " ").trim().take(MAX_TEXT)))
        while (actions.size > MAX) actions.removeAt(0)
    }

    /** The newest action of [what] that has no outcome yet gets it. True when one was found. */
    @Synchronized
    fun finish(what: String, ok: Boolean): Boolean {
        val i = actions.indexOfLast { it.what == what && it.ok == null }
        if (i < 0) return false
        actions[i] = actions[i].copy(ok = ok)
        return true
    }

    /**
     * Something the user did by hand (a tap on the Alarms screen, a notification or the ring screen), or another app did
     * ([by] "system"): logged as done and sent, so the assistant knows without asking (owner 2026-11-29, backlog row 915).
     */
    fun done(by: String, what: String, text: String) {
        start(by, what, text)
        finish(what, true)
        PhoneStateSync.actionsChanged()
    }

    private var clockAlarm: String? = null

    /** The Clock app's (or any other app's) next alarm changed to [at] ("Tue 07:00", or null for none): logged once per change. */
    @Synchronized
    fun otherAppAlarm(at: String?) {
        val text = at ?: "none"
        if (text == clockAlarm) return
        clockAlarm = text
        done("system", "clock_app_next_alarm", text)
    }

    @Synchronized
    fun recent(): List<PhoneState.Action> = actions.toList()

    /** What goes to the server: the list while "Tell the assistant what the phone did" is on, nothing when it is off. */
    fun forState(on: Boolean): List<PhoneState.Action> = if (on) recent() else emptyList()

    @Synchronized
    internal fun clear() = actions.clear()
}

package app.wakelark.timers

import java.time.LocalDateTime
import java.time.ZoneId

/**
 * What the phone does and says for a [ReminderCommand], decided without Android so it can be
 * table-tested: [plan] returns the spoken line and the changes to make ([create], [cancel]),
 * and VoiceService applies them to [TimerManager]. [reminders] is the timers with the remind flag.
 */
object ReminderReply {
    class Outcome(
        val say: String,
        /** Reminder to start: label and the time it fires. */
        val create: ReminderCommand.Set? = null,
        val cancel: List<TimerManager.Timer> = emptyList(),
    )

    private const val LIST_MAX = 3

    fun plan(cmd: ReminderCommand, reminders: List<TimerManager.Timer>, now: LocalDateTime, zone: ZoneId = ZoneId.systemDefault()): Outcome = when (cmd) {
        is ReminderCommand.Set ->
            Outcome("I'll remind you ${ReminderCommand.spokenWhen(cmd.at, now)} to ${cmd.label}.", create = cmd)
        is ReminderCommand.Past ->
            Outcome("That time has already passed. Say a later time.")
        ReminderCommand.Query -> Outcome(query(reminders, now, zone))
        is ReminderCommand.Cancel -> cancel(cmd, reminders, now, zone)
    }

    private fun item(t: TimerManager.Timer, now: LocalDateTime, zone: ZoneId): String =
        "${t.label} ${ReminderCommand.spokenWhen(ReminderCommand.toLocal(t.endsAt, zone), now)}"

    private fun query(reminders: List<TimerManager.Timer>, now: LocalDateTime, zone: ZoneId): String {
        if (reminders.isEmpty()) return "No reminders are set."
        val shown = reminders.take(LIST_MAX).map { item(it, now, zone) }
        val more = reminders.size - shown.size
        val head = if (reminders.size == 1) "You have one reminder: " else "You have ${reminders.size} reminders: "
        val body = when {
            shown.size == 1 -> shown[0]
            else -> shown.dropLast(1).joinToString(", ") + ", and " + shown.last()
        }
        return head + body + (if (more > 0) ", and $more more." else ".")
    }

    private fun cancel(cmd: ReminderCommand.Cancel, reminders: List<TimerManager.Timer>, now: LocalDateTime, zone: ZoneId): Outcome {
        if (reminders.isEmpty()) return Outcome("No reminders are set.")
        if (cmd.label == null) {
            return when {
                cmd.all -> Outcome(if (reminders.size == 1) "Cancelled the reminder to ${reminders[0].label}." else "Cancelled all ${reminders.size} reminders.", cancel = reminders)
                reminders.size == 1 -> Outcome("Cancelled ${reminders[0].name}.", cancel = reminders)
                else -> Outcome("You have ${reminders.size} reminders: ${names(reminders)}. Say which one, or cancel all reminders.")
            }
        }
        val want = cmd.label.lowercase()
        val hits = reminders.filter { t ->
            val l = t.label?.lowercase() ?: return@filter false
            l.contains(want) || want.contains(l)
        }
        return when {
            hits.isEmpty() -> Outcome("No reminder matches ${cmd.label}.")
            hits.size == 1 || cmd.all -> Outcome(if (hits.size == 1) "Cancelled ${hits[0].name}." else "Cancelled ${hits.size} reminders.", cancel = hits)
            else -> Outcome("Several reminders match: ${names(hits)}. Say which one.")
        }
    }

    private fun names(ts: List<TimerManager.Timer>) = ts.take(LIST_MAX).joinToString(", ") { it.name }
}

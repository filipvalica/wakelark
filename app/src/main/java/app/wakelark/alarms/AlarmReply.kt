package app.wakelark.alarms

import java.time.LocalDateTime
import java.time.ZoneId

/**
 * What the phone says and does for an [AlarmCommand], decided without Android so it can be
 * table-tested. [AlarmRunner] applies the plan.
 *
 * Alarms set by voice are Wakelark's own: Android has no call that deletes an alarm in the
 * Clock app, so an alarm handed over there could never be turned off by voice. Listing and deleting
 * therefore work on Wakelark's alarms only, and a request that names an alarm Wakelark does not hold
 * says so plainly instead of guessing at the Clock app.
 */
object AlarmReply {
    /** An alarm Wakelark rings itself. */
    data class Own(val id: Int, val at: LocalDateTime)

    /**
     * Milliseconds from [nowMs] until [at] in [zone], counted on the instant timeline. Counting
     * between two LocalDateTimes ignores a DST change in between (the alarm would ring an hour
     * off), so the zone is applied first. At least one second.
     */
    fun delayMs(at: LocalDateTime, zone: ZoneId, nowMs: Long): Long =
        (at.atZone(zone).toInstant().toEpochMilli() - nowMs).coerceAtLeast(1000L)

    fun setLine(at: LocalDateTime, now: LocalDateTime) = "Alarm set for ${AlarmTime.spoken(at, now)}."

    /** One of Wakelark's alarms already at [at] (to the minute): setting it again makes a duplicate a delete then has to sort out. */
    fun alreadySet(at: LocalDateTime, own: List<Own>): Own? =
        own.firstOrNull { it.at.truncatedTo(java.time.temporal.ChronoUnit.MINUTES) == at.truncatedTo(java.time.temporal.ChronoUnit.MINUTES) }

    fun alreadySetLine(at: LocalDateTime, now: LocalDateTime) = "You already have an alarm for ${AlarmTime.spoken(at, now)}."

    /**
     * The line when the alarm is saved but Android will not let it ring (notifications, or the alarm channel, are off):
     * a failure by the result contract, because a silent alarm is not a set alarm.
     */
    fun silentLine(at: LocalDateTime, now: LocalDateTime) =
        "I couldn't make sure the ${AlarmTime.spoken(at, now)} alarm will ring: notifications are off for Wakelark. Turn them on in the phone's settings."

    /** The alarm is set and will ring, but Android will not open the Snooze and Stop screen: said at once, not found at 6 AM. */
    fun noScreenLine(at: LocalDateTime, now: LocalDateTime) =
        "${setLine(at, now)} Full screen alerts are off for Wakelark, so it will ring without the Snooze and Stop screen. Allow them in the phone's settings, Apps, Wakelark."

    /** The alarm could not be scheduled at all. */
    const val SET_FAILED_LINE = "I couldn't set the alarm."

    const val PAST_LINE = "That time has already passed. Say a later time."

    fun justPassedLine(time: java.time.LocalTime) = "That time just passed. Say set an alarm for tomorrow at ${AlarmTime.clock(time)} if you want it then."

    const val CLOCK_NOTE = "Alarms set in the Clock app are managed there."

    /** Wakelark's own alarms, nothing more: the phone cannot see the Clock app's list and does not pretend to. */
    fun query(own: List<Own>, now: LocalDateTime): String {
        val times = own.map { it.at }.sorted()
        return when (times.size) {
            0 -> "No alarm is set in Wakelark. $CLOCK_NOTE"
            1 -> "You have one alarm, at ${AlarmTime.listed(times[0], now)}."
            else -> "You have ${times.size} alarms: ${times.map { AlarmTime.listed(it, now) }.let { it.dropLast(1).joinToString(", ") + " and " + it.last() }}."
        }
    }

    /** [cancelOwn] now, then say [say]. */
    class CancelPlan(val cancelOwn: List<Own>, val say: String)

    /** "today", "tomorrow" or "on Friday" for the day a cancel names; null when none. */
    private fun dayWord(c: AlarmCommand.Cancel, now: LocalDateTime): String? = c.day?.let { d ->
        when (java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), d)) {
            0L -> "today"
            1L -> "tomorrow"
            else -> "on ${d.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)}"
        }
    }

    /** "7 AM" / "7 o'clock": the time as the user named it. */
    private fun timeWord(c: AlarmCommand.Cancel): String {
        val t = c.time ?: return ""
        if (c.hasHalf) return AlarmTime.clock(t)
        val h = if (t.hour % 12 == 0) 12 else t.hour % 12
        return if (t.minute == 0) "$h o'clock" else "$h:%02d".format(t.minute)
    }

    /**
     * Which of [own] "[cmd]" turns off, and the one line to say. A named time that is not one of ours is a plain
     * "not one of Wakelark's alarms" (an "I don't" line, so the result log reads ok=false). Two alarms at the same
     * time on different days: without a day the soonest goes and the line says how many remain.
     */
    fun cancel(cmd: AlarmCommand.Cancel, own: List<Own>, now: LocalDateTime, off: List<LocalDateTime> = emptyList()): CancelPlan {
        fun named(all: List<LocalDateTime>): List<LocalDateTime> {
            val onDay = if (cmd.day != null) all.filter { it.toLocalDate() == cmd.day } else all
            return if (cmd.time != null) onDay.filter { AlarmCommand.matches(cmd.time, cmd.hasHalf, it.toLocalTime()) } else onDay
        }
        val sorted = own.sortedBy { it.at }
        val matching = named(sorted.map { it.at }).let { ats -> sorted.filter { it.at in ats } }
        // A named time takes every alarm at that exact time and day: duplicates are one alarm to the owner (rig 2026-11-23 15:37,
        // five 6:47s; it asked which). Another day at the same time stays set and is mentioned.
        val picked = if (cmd.all) matching else matching.filter { it.at == matching.firstOrNull()?.at }
        if (picked.isEmpty()) {
            val day = dayWord(cmd, now)
            // One Wakelark turned off itself, a turn or two ago (car test 2026-11-22: it said "not one of Wakelark's alarms").
            val already = if (cmd.time != null) named(off.sorted()).firstOrNull() else null
            val say = when {
                already != null -> "Your alarm for ${AlarmTime.spoken(already, now)} is already off."
                cmd.time != null -> "I don't have a ${timeWord(cmd)} alarm${day?.let { " $it" }.orEmpty()}. It is not one of Wakelark's alarms; alarms set in the Clock app are managed there."
                cmd.all -> "No alarm is set in Wakelark${day?.let { " for ${it.removePrefix("on ")}" }.orEmpty()}. $CLOCK_NOTE"
                else -> "I don't have an alarm set in Wakelark${day?.let { " for ${it.removePrefix("on ")}" }.orEmpty()}. $CLOCK_NOTE"
            }
            return CancelPlan(emptyList(), say)
        }
        val rest = matching.size - picked.size
        val did = if (cmd.deleted) "Deleted" else "Turned off"
        val line = when {
            picked.size > 1 && !cmd.all && cmd.time != null -> "$did your ${AlarmTime.spoken(picked[0].at, now)} alarm (it was set ${picked.size} times)."
            picked.size > 1 -> "$did ${picked.size} alarms."
            else -> "$did your ${AlarmTime.spoken(picked[0].at, now)} alarm."
        }
        val more = when {
            cmd.time == null -> ""
            rest == 1 -> " One more at that time is still set."
            rest > 1 -> " $rest more at that time are still set."
            else -> ""
        }
        return CancelPlan(picked, line + more)
    }
}

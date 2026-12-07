package app.wakelark.alarms

import android.content.Context
import android.os.Handler
import app.wakelark.timers.TimerManager
import app.wakelark.util.AppLogger
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Sets, lists and turns off alarms for [AlarmCommand].
 *
 * Every alarm set by voice is Wakelark's own ([TimerManager] alarm, registered with setAlarmClock so it is exact, shows
 * as the phone's next alarm and is exempt from Doze). It is no longer handed to the Clock app: Android has no
 * call that deletes a Clock alarm, so an alarm handed over could never be turned off by voice. Listing and turning off
 * work on Wakelark's alarms only ([AlarmReply]); alarms set in the Clock app are managed there.
 */
class AlarmRunner(private val context: Context, @Suppress("UNUSED_PARAMETER") handler: Handler) {
    private val zone = ZoneId.systemDefault()

    /** Nothing is delayed any more (the Clock app read-back is gone); kept so the caller's reset on a new utterance still compiles. */
    fun cancelPending() {}

    private fun own(): List<AlarmReply.Own> =
        TimerManager.list(context).filter { it.alarm }.map { AlarmReply.Own(it.id, LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(it.endsAt), zone)) }

    /** Runs [cmd]; [say] gets the one line to speak. */
    fun run(cmd: AlarmCommand, ringingAnswered: Boolean, say: (String) -> Unit) {
        val now = LocalDateTime.now()
        when (cmd) {
            AlarmCommand.Past -> say(AlarmReply.PAST_LINE)
            is AlarmCommand.JustPassed -> say(AlarmReply.justPassedLine(cmd.time))
            AlarmCommand.Query -> say(AlarmReply.query(own(), now))
            is AlarmCommand.Set -> say(set(cmd, now))
            is AlarmCommand.Cancel -> {
                val bare = cmd.time == null && !cmd.all && cmd.day == null
                // "Turn off the alarm" while Wakelark's own alarm rings (it is not spoken, so the timer words never see it): silence it.
                if (bare && TimerManager.silenceAlarms(context)) { say("Okay."); return }
                // Right after a spoken timer rang, the words already stopped it.
                if (ringingAnswered && bare) { say("Okay."); return }
                val plan = AlarmReply.cancel(cmd, own(), now, turnedOff.filter { it.isAfter(now) })
                val timers = TimerManager.list(context)
                plan.cancelOwn.forEach { o -> timers.firstOrNull { it.id == o.id }?.let { TimerManager.cancel(context, it) } }
                turnedOff.addAll(plan.cancelOwn.map { it.at })
                AppLogger.i(TAG, "alarm cancel: ${plan.cancelOwn.size} of Wakelark's alarms turned off")
                say(plan.say)
            }
        }
    }

    private fun set(cmd: AlarmCommand.Set, now: LocalDateTime): String {
        AlarmReply.alreadySet(cmd.at, own())?.let { AppLogger.i(TAG, "alarm: one is already set at that time (id=${it.id}), not adding another"); return AlarmReply.alreadySetLine(it.at, now) }
        val ms = AlarmReply.delayMs(cmd.at, zone, System.currentTimeMillis())
        val t = try {
            TimerManager.start(context, ms, cmd.label, alarm = true)
        } catch (e: Exception) {
            AppLogger.w(TAG, "alarm: could not schedule (${e.javaClass.simpleName}: ${e.message})")
            return AlarmReply.SET_FAILED_LINE
        }
        val canRing = TimerManager.canRing(context)
        AppLogger.i(TAG, "alarm: path=own (rings in ${ms / 1000}s) id=${t.id} canRing=$canRing")
        return when {
            !canRing -> AlarmReply.silentLine(cmd.at, now)
            !TimerManager.canShowRingScreen(context) -> AlarmReply.noScreenLine(cmd.at, now)
            else -> AlarmReply.setLine(cmd.at, now)
        }
    }

    companion object {
        private const val TAG = "AlarmRunner"
        /** Alarms turned off by voice while the process lives, still in the future: a second delete says "already off". */
        private val turnedOff = java.util.concurrent.CopyOnWriteArrayList<LocalDateTime>()
    }
}

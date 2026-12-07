package app.wakelark.timers

import app.wakelark.service.Conversation
import android.content.Context
import android.os.Handler
import app.wakelark.audio.CallState
import app.wakelark.audio.ConversationAudio
import app.wakelark.util.AppLogger

/**
 * Timers and reminders by voice: answers timer and reminder commands, and speaks a finished
 * timer, repeating it until it is answered and then ringing its notification.
 */
class TimerVoice(private val context: Context, private val handler: Handler, private val conv: Conversation, private val host: Host) {

    /** What the voice service lends: its conversation state and how it speaks. */
    interface Host {
        val voiceModeOn: Boolean
        fun maybeAnnounce(): Boolean
        fun announceWait(replyFlowOpen: Boolean): AnnounceGate.Wait
        fun appendAssistantMessage(text: String)
        fun speakLocal(text: String)
        fun startAnnouncement(line: String, opensMic: Boolean, delayMs: Long)
    }

    /** Timers that went off and are waiting to be spoken. */
    val timerQueue = ArrayDeque<TimerManager.Timer>()
    /** Timers that went off and have not been answered yet; repeated every TIMER_REPEAT_MS. */
    val ringingTimers = mutableListOf<TimerManager.Timer>()
    /** Ids of ringing timers whose line has been spoken at least once: only these are answered by any words. */
    private val announcedTimers = mutableSetOf<Int>()
    private var timerRepeatsLeft = 0
    /** Keeps the hook that waits behind a spoken timer line (timers/TimerAnnouncer.kt decides). */
    val timerAnnouncer = TimerAnnouncer<() -> Unit>()

    private val timerRepeatRunnable: Runnable = object : Runnable {
        override fun run() {
            if (ringingTimers.isEmpty()) return
            if (timerRepeatsLeft <= 0 || !host.voiceModeOn) {
                AppLogger.i(TAG, "Timer still not answered — ringing the notification")
                TimerRinging.escalate(ringingTimers, timerQueue, announcedTimers) { it.id }
                    .forEach { TimerManager.ringUntilDismissed(context, it) }
                return
            }
            if (CallState.inCall(context)) {
                // Neither spoken nor rung over a call: the repeats wait until it ends.
                handler.postDelayed(this, TIMER_REPEAT_MS)
                return
            }
            timerRepeatsLeft--
            ringingTimers.forEach { t -> if (timerQueue.none { it.id == t.id }) timerQueue.addLast(t) }
            AppLogger.i(TAG, "Timer not answered — repeating (${timerRepeatsLeft} repeats left)")
            // Not a good moment (the assistant mid-reply): try again later so the chain cannot die
            // before the ringing fallback.
            if (!host.maybeAnnounce()) handler.postDelayed(this, TIMER_REPEAT_MS)
        }
    }

    /**
     * A timer finished. Spoken at once when the line is free. Mid-reply or mid-sentence it used
     * to wait in silence (its notification is posted silent while voice mode is on), and the
     * repeat chain that ends in a ringing notification started only once it was spoken, so a
     * turn that ended another way (a "Sent." countdown, a held reply) could leave it unsaid
     * and unrung. Now the alarm tone plays at once, the line is the
     * next thing spoken, and the repeats start counting from here.
     */
    fun onTimerFired(t: TimerManager.Timer) {
        timerQueue.addLast(t)
        ringingTimers.add(t)
        timerRepeatsLeft = TIMER_REPEATS
        if (host.maybeAnnounce()) return
        AppLogger.i(TAG, "Timer done: held until the current turn ends")
        if (!CallState.inCall(context)) playTimerTone()
        handler.removeCallbacks(timerRepeatRunnable)
        handler.postDelayed(timerRepeatRunnable, TIMER_REPEAT_MS)
    }

    /**
     * A short alarm beep over whatever is playing, so a timer is heard when it finishes even
     * while the assistant is talking. A system tone, not a sound file: nothing to license or
     * ship. On the call stream while the app holds the headset (that is where the
     * conversation is heard), else the alarm stream, which plays with media muted.
     */
    private fun playTimerTone() {
        try {
            val stream = if (ConversationAudio.holding) android.media.AudioManager.STREAM_VOICE_CALL else android.media.AudioManager.STREAM_ALARM
            val tone = android.media.ToneGenerator(stream, 90)
            tone.startTone(android.media.ToneGenerator.TONE_PROP_BEEP2, TIMER_TONE_MS)
            handler.postDelayed({ try { tone.release() } catch (_: Exception) { } }, TIMER_TONE_MS + 300L)
            AppLogger.i(TAG, "Timer tone played (${if (ConversationAudio.holding) "headset" else "alarm"} stream)")
        } catch (e: Exception) {
            AppLogger.w(TAG, "Timer tone failed: ${e.message}")
        }
    }

    /**
     * Speech just ended and a hook ([afterSpeaking]) is waiting: a finished timer is said first
     * and the hook runs after it. Without this the hook (end the conversation after "Sent.",
     * run a [[do:]] command) skipped the announcement. Returns false when no timer was spoken.
     */
    fun announceTimerBefore(next: () -> Unit): Boolean {
        // The conversation already ended (a cancel while a line played): a timer spoken now would open one
        // with no hook to close it. It stays queued for the repeat.
        if (!conv.isVoiceActive) { timerAnnouncer.clear(); return false }
        if (timerAnnouncer.beforeHook(timerQueue.isNotEmpty(), host.voiceModeOn, CallState.inCall(context)) == TimerAnnouncer.Before.RUN_HOOK) {
            timerAnnouncer.clear()
            return false
        }
        conv.afterSpeaking = next
        timerAnnouncer.park(next)
        if (maybeAnnounceTimer()) return true
        conv.afterSpeaking = null
        timerAnnouncer.clear()
        return false
    }

    /**
     * Dismiss or Cancel tapped on a finished timer's notification, or the notification swiped
     * away. Only the notification used to go: the spoken repeats kept coming 45 s apart and
     * then rang the notification again, so a dismissed timer came back.
     * Other timers still ringing keep repeating.
     */
    fun onTimerDismissed(id: Int) {
        val stop = TimerRinging.dismiss(id, ringingTimers, timerQueue, announcedTimers) { it.id }
        if (stop) handler.removeCallbacks(timerRepeatRunnable)
        AppLogger.i(TAG, "Timer $id dismissed from the notification" + if (stop) ", stopped repeating" else "")
    }

    /** Returns true if any ringing timer counted as answered. Only those lose their notification. */
    fun acknowledgeTimers(dismissSaid: Boolean): Boolean {
        val answered = TimerRinging.acknowledge(ringingTimers, timerQueue, announcedTimers, dismissSaid) { it.id }
        if (answered.isEmpty()) {
            AppLogger.i(TAG, "Timer not spoken yet: still queued after these words")
            return false
        }
        if (ringingTimers.isEmpty()) handler.removeCallbacks(timerRepeatRunnable)
        answered.forEach { TimerManager.dismissDone(context, it.id) }
        AppLogger.i(TAG, "Timer answered: stopped repeating ${answered.size}" + if (ringingTimers.isEmpty()) "" else ", ${ringingTimers.size} still ringing")
        return true
    }

    /** Speak the next finished timer if now is a good moment. Same rules as a text, but it is
     *  read on the speaker when no earbuds are connected: a timer has to be heard. */
    fun maybeAnnounceTimer(): Boolean {
        if (timerQueue.isEmpty()) return false
        // A timer may cut into a text being read, so the reply flow does not hold it.
        when (host.announceWait(replyFlowOpen = false)) {
            AnnounceGate.Wait.NONE -> Unit
            // Never over a question or a countdown: the next word is its answer. The 45 s repeat tries again.
            AnnounceGate.Wait.FLOW -> { conv.textHeldByFlow = true; return false }
            else -> return false
        }
        val say = timerQueue.joinToString(" ") { it.doneLine }
        timerQueue.forEach { announcedTimers += it.id }
        timerQueue.clear()
        AppLogger.i(TAG, "Announcing a finished timer")
        host.appendAssistantMessage(say)
        handler.removeCallbacks(timerRepeatRunnable)
        handler.postDelayed(timerRepeatRunnable, TIMER_REPEAT_MS)
        if (conv.isVoiceActive) {
            host.speakLocal(say)
            return true
        }
        ConversationAudio.acquire(context)
        // With no earbuds it is read on the speaker at once: a timer has to be heard.
        host.startAnnouncement(say, opensMic = true, delayMs = if (ConversationAudio.holding) 1200L else 200L)
        return true
    }

    /** Sets, lists or cancels phone reminders (timers/ReminderReply) and returns what to say. */
    fun reminderReply(cmd: ReminderCommand): String {
        val now = java.time.LocalDateTime.now()
        val o = ReminderReply.plan(cmd, TimerManager.list(context).filter { it.remind }, now)
        o.cancel.forEach { TimerManager.cancel(context, it) }
        o.create?.let { c ->
            val ms = app.wakelark.alarms.AlarmReply.delayMs(c.at, java.time.ZoneId.systemDefault(), System.currentTimeMillis()).coerceAtLeast(1000L)   // real time across a clock change
            TimerManager.start(context, ms, c.label, remind = true)
        }
        return o.say
    }

    /** The spoken answer to a timer command, or null to let the utterance go on to the assistant. */
    fun timerReply(cmd: TimerCommand, wasRinging: Boolean, stopWord: Boolean = false): String? = when (cmd) {
        // A ringing alarm is silenced only by "stop" / "got it", not by "okay" or "thanks" (ordinary answers to the assistant).
        is TimerCommand.Dismiss -> if (wasRinging || (stopWord && TimerManager.silenceAlarms(context))) "Okay." else null
        is TimerCommand.Set -> {
            val t = TimerManager.start(context, cmd.durationMs, cmd.label, cmd.remind)
            val d = TimerCommand.spoken(cmd.durationMs)
            when {
                t.remind -> "I'll remind you in $d to ${cmd.label}."
                cmd.label != null -> "Timer set: $d for the ${cmd.label}."
                else -> "Timer set for $d."
            }
        }
        is TimerCommand.Query -> {
            val now = System.currentTimeMillis()
            val ts = TimerManager.find(context, cmd.label).filter { !it.alarm }
            when {
                ts.isEmpty() && cmd.label != null -> "No ${cmd.label} timer is running."
                ts.isEmpty() -> "No timers are running."
                else -> ts.joinToString(" ") { t ->
                    "${TimerCommand.spokenLeft(t.endsAt - now).replaceFirstChar { it.uppercase() }} left on ${t.name}."
                }
            }
        }
        is TimerCommand.Cancel -> if (cmd.withStopwatch) {
            val ts = TimerManager.find(context, null).filter { !it.alarm }
            val sw = StopwatchManager.state(context)
            ts.forEach { TimerManager.cancel(context, it) }
            StopwatchManager.run(context, StopwatchCommand.CLEAR)
            TimerCommand.cancelBothReply(ts.size, sw.startedAt != null || sw.stoppedElapsedMs != null)
        } else {
            val ts = (if (cmd.id != null) TimerManager.list(context).filter { it.id == cmd.id } else TimerManager.find(context, cmd.label)).filter { !it.alarm }
            when {
                ts.isEmpty() && cmd.id != null -> "There is no timer ${cmd.id}."
                ts.isEmpty() -> if (cmd.label != null) "No ${cmd.label} timer is running." else "No timers are running."
                ts.size == 1 || cmd.all -> {
                    ts.forEach { TimerManager.cancel(context, it) }
                    if (ts.size == 1) "Cancelled ${ts[0].name}." else "Cancelled all ${ts.size} timers."
                }
                else -> "You have ${ts.size} timers: ${ts.joinToString(", ") { it.name }}. Say which one, or cancel all timers."
            }
        }
    }

    private companion object {
        const val TAG = "VoiceService"
        /** An unanswered timer is said again after this long, [TIMER_REPEATS] more times. */
        const val TIMER_REPEAT_MS = 45_000L
        const val TIMER_REPEATS = 2
        const val TIMER_TONE_MS = 600
    }
}

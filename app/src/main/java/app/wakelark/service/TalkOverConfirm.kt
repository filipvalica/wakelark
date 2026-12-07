package app.wakelark.service

/**
 * Talk-over is confirmed before it commits. A trigger only holds the reply (soft hold);
 * real words commit the hold, and with no words inside [WINDOW_MS] the reply resumes at
 * once with no cue and no action from the user (2026-10-30: traffic stopped the reply twelve
 * times and each stop waited ~5 s for a blank recognizer result, so the owner often spoke
 * into a gap and dropped the reply). Pure, so the decision is table-tested.
 */
object TalkOverConfirm {
    const val WINDOW_MS = 1_200L
    enum class Verdict { WAIT, COMMIT, RESUME }

    /** [sinceTriggerMs] since the hold; [wordsHeard] a non-blank partial arrived. */
    fun decide(sinceTriggerMs: Long, wordsHeard: Boolean, windowMs: Long = WINDOW_MS): Verdict = when {
        wordsHeard -> Verdict.COMMIT
        sinceTriggerMs >= windowMs -> Verdict.RESUME
        else -> Verdict.WAIT
    }

    /** What the confirm window's timer does at a check; [Recheck] and [Extend] re-arm it, [Resume] ends the window. */
    sealed interface Step {
        object Commit : Step
        data class Recheck(val inMs: Long) : Step
        data class Extend(val ms: Long) : Step
        /** [repeatIsStop]: a second wordless talk-over soon after a resumed one is a "stop". */
        data class Resume(val repeatIsStop: Boolean) : Step
    }

    /** One check of the confirm window: [decide], then [extendMs] at the deadline, then [repeatIsStop]. */
    fun step(sinceTriggerMs: Long, wordsHeard: Boolean, speechBeganSinceTrigger: Boolean, extendedOnce: Boolean, sinceLastResumeMs: Long?): Step =
        when (decide(sinceTriggerMs, wordsHeard)) {
            Verdict.COMMIT -> Step.Commit
            Verdict.WAIT -> Step.Recheck(WINDOW_MS - sinceTriggerMs)
            Verdict.RESUME -> {
                val more = extendMs(speechBeganSinceTrigger, sinceTriggerMs, extendedOnce)
                if (more > 0L) Step.Extend(more) else Step.Resume(repeatIsStop(sinceLastResumeMs))
            }
        }

    /** The confirm window never runs past this, counted from the trigger. */
    const val MAX_WAIT_MS = 2_000L

    /**
     * Extra wait at the deadline. Speech began after the trigger but no words have come yet
     * (partials trail speech by 0.5 to 1 s): wait once more, up to [MAX_WAIT_MS] from the
     * trigger, so the reply never resumes over speech under way. Else 0.
     */
    fun extendMs(speechBeganSinceTrigger: Boolean, sinceTriggerMs: Long, extendedOnce: Boolean): Long =
        if (!extendedOnce && speechBeganSinceTrigger && sinceTriggerMs < MAX_WAIT_MS) MAX_WAIT_MS - sinceTriggerMs else 0L

    /**
     * Words from the confirm window's recognizer that land just after the reply resumed. The
     * recognizer flushes its last partial when it is stopped at the resume, so words said inside
     * the window can arrive a moment late (2026-11-07 17:22:14: "please stop" came 193 ms after
     * the resume and was dropped as a stray result, so he had to say stop a third time).
     */
    const val LATE_WORDS_MS = 1_500L

    /** Late non-blank words within [LATE_WORDS_MS] of a talk-over resume keep the interruption. */
    fun keepLateWords(sinceResumeMs: Long, resumedFromTalkOver: Boolean, heard: String): Boolean =
        resumedFromTalkOver && heard.isNotBlank() && sinceResumeMs in 0..LATE_WORDS_MS

    /**
     * Words the recognizer still delivers after a turn was sent, before any reply text: he carried on
     * talking. 2026-11-12 12:57:49, "Have the raw images" came 3.4 s after the send and was dropped, and
     * the reply then asked what to do with them. Kept as the next turn, sent when the reply is done.
     * One word is more often noise or a stray result than a thought, so it takes two.
     */
    fun keepAfterSend(heard: String, replyStarted: Boolean, streaming: Boolean): Boolean =
        streaming && !replyStarted && heard.trim().split(Regex("\\s+")).size >= 2

    /**
     * The wake listener judges a talk-over burst before the recognizer is called. The trigger needs 300 ms of
     * loud speech, so a one-word "stop" was over before the recognizer opened and the reply resumed (2026-11-10
     * 11:46, three tries in the car, "Talk-over: no words, resumed"); "Hey Isaac" lost the same race (t211 part A).
     * The listener keeps running after the trigger: a burst that ends within [SHORT_BURST_MS] is checked for the
     * stop keyword and the wake phrase (fed [FLUSH_MS] of silence so the model can finish the word at once); a
     * burst that goes on is a sentence and goes to the recognizer as before.
     */
    const val SHORT_BURST_MS = 700L
    /** This much quiet after the last loud chunk ends a short burst. */
    const val QUIET_MS = 200L
    /** Silence fed after a short burst; the stop bench needed 0.3 s (p50) to 0.5 s (p90) after the word. */
    const val FLUSH_MS = 600L
    /** The service treats a burst with no verdict by now as a sentence (the listener died or never answered). */
    const val BURST_TIMEOUT_MS = 1_500L

    enum class Burst { WAIT, SHORT, LONG }
    /** What a judged burst turned out to be. */
    enum class BurstEnd { LONG, STOP, WAKE, NOISE }

    /** [sinceTriggerMs] now since the trigger; [lastVoiceMs] the last loud chunk since the trigger (0 = the trigger). */
    fun burst(sinceTriggerMs: Long, lastVoiceMs: Long): Burst = when {
        lastVoiceMs > SHORT_BURST_MS -> Burst.LONG
        sinceTriggerMs - lastVoiceMs >= QUIET_MS -> Burst.SHORT
        else -> Burst.WAIT
    }

    /** A short burst's verdict from the keyword the listener spotted in it ("" for none). */
    fun shortEnd(keyword: String, wakeTag: String): BurstEnd = when (keyword) {
        STOP_TAG -> BurstEnd.STOP
        wakeTag -> BurstEnd.WAKE
        else -> BurstEnd.NOISE
    }

    const val STOP_TAG = "stop"

    /**
     * A second talk-over trigger this soon after one that was resumed as noise (or as no words) is a "stop" that
     * the stop-word spotter missed. 2026-11-13 18:42:14, 18:42:17, 18:42:19: three "stop"s over one reply, the first
     * two judged NOISE (loud only 100 to 300 ms) and the reply resumed each time. [sinceLastResumeMs] is the time
     * since the earlier resume, or a negative number / null for none. The long-burst path (a sentence) never asks.
     */
    const val REPEAT_STOP_MS = 4_000L
    fun repeatIsStop(sinceLastResumeMs: Long?): Boolean = sinceLastResumeMs != null && sinceLastResumeMs in 0..REPEAT_STOP_MS

    /** A reply that resumes keeps the hook it had; one set meanwhile (a later stream event) wins. */
    fun <H : Any> restoreHook(current: H?, saved: H?): H? = current ?: saved
}

/**
 * Whether talking over the reply may interrupt. [mode] is the Interrupting setting when the
 * settings page provides one ("auto", "talk", "wake", "off"; Settings key `interrupt_mode`),
 * otherwise null and the existing talk_over switch decides: on behaves as Auto, because
 * Auto is the default and is what fixes the traffic stops.
 */
object InterruptPolicy {
    enum class Mode { AUTO, TALK, WAKE, OFF }

    fun resolve(stored: String?, talkOverSwitch: Boolean, bargeInSwitch: Boolean): Mode = when (stored?.lowercase()) {
        "auto" -> Mode.AUTO
        "talk", "both" -> Mode.TALK
        "wake" -> Mode.WAKE
        "off" -> Mode.OFF
        else -> if (!bargeInSwitch) Mode.OFF else if (talkOverSwitch) Mode.AUTO else Mode.WAKE
    }

    /** Talk-over armed at all (earbuds/car only is checked by the caller). */
    fun talkOverArmed(mode: Mode) = mode == Mode.AUTO || mode == Mode.TALK
    /** The noise helper pauses talk-over in Auto only. */
    fun pausesInNoise(mode: Mode) = mode == Mode.AUTO
}

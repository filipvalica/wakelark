package app.wakelark.timers

import app.wakelark.timers.TimerAnnouncer.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The decisions around speaking a finished timer (2026-10-29 review of the timer work). */
class TimerAnnouncerTest {
    private val hook: () -> Unit = {}
    private fun announcer() = TimerAnnouncer<() -> Unit>()

    @Test
    fun aQueuedTimerIsSaidBeforeTheHookWhenVoiceModeIsOnAndNoCall() {
        val a = announcer()
        assertEquals(Before.SAY_TIMER_FIRST, a.beforeHook(timerQueued = true, voiceMode = true, inCall = false))
        assertEquals(Before.RUN_HOOK, a.beforeHook(timerQueued = false, voiceMode = true, inCall = false))
        assertEquals(Before.RUN_HOOK, a.beforeHook(timerQueued = true, voiceMode = false, inCall = false))
        assertEquals(Before.RUN_HOOK, a.beforeHook(timerQueued = true, voiceMode = true, inCall = true))
    }

    @Test
    fun theHookIsHandedBackOnceWhenTheTimerLineEnds() {
        val a = announcer()
        a.park(hook)
        assertSame(hook, a.waiting)
        assertSame(hook, a.take())
        assertNull(a.take())
    }

    /**
     * Talking over the timer line must not lose a promised "Calling Sam now", and must not run
     * it on top of the user's words either: the speaking-done that the barge-in itself causes
     * opens the mic, the next one (end of the barge-in turn) runs the hook.
     */
    @Test
    fun bargingInOverTheTimerLineKeepsTheHookForTheEndOfTheTurn() {
        val a = announcer()
        a.park(hook)
        a.bargeIn()
        assertNull(a.afterSpeech())          // caused by ttsEngine.stop(): the mic opens
        assertSame(hook, a.waiting)          // still parked
        assertSame(hook, a.afterSpeech())    // end of the barge-in turn's reply
        assertNull(a.afterSpeech())
    }

    @Test
    fun bargingInOverAnOrdinaryReplyKeepsNothing() {
        val a = announcer()
        a.bargeIn()
        assertNull(a.afterSpeech())
        assertNull(a.afterSpeech())
    }

    @Test
    fun aTornDownConversationLeavesNothingWaiting() {
        val a = announcer()
        a.park(hook)
        a.bargeIn()
        a.clear()
        assertNull(a.waiting)
        assertNull(a.afterSpeech())
    }

    /** The assistant's own directive text counted as the user answering the timer. */
    @Test
    fun aDirectiveTurnNeverAcknowledgesATimer() {
        assertFalse(TimerAnnouncer.mayAcknowledge(directive = true))
        assertTrue(TimerAnnouncer.mayAcknowledge(directive = false))
    }

    /** A kitchen timer must not wait for a call to end: in a call the notification rings as an alarm. */
    @Test
    fun aTimerDuringACallIsLeftToTheNotification() {
        assertTrue(TimerAnnouncer.handledByVoice(voiceMode = true, inCall = false))
        assertFalse(TimerAnnouncer.handledByVoice(voiceMode = true, inCall = true))
        assertFalse(TimerAnnouncer.handledByVoice(voiceMode = false, inCall = false))
    }
}

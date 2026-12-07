package app.wakelark.timers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerRingingTest {
    private fun t(id: Int, label: String? = null) = TimerManager.Timer(id, label, 0L, 60_000L)

    @Test
    fun dismissingTheOnlyRingingTimerStopsTheRepeats() {
        val ringing = mutableListOf(t(1))
        val queue = ArrayDeque(listOf(t(1)))
        assertTrue(TimerRinging.dismiss(1, ringing, queue) { it.id })
        assertTrue(ringing.isEmpty())
        // A repeat already queued for speaking must not be read out after the tap.
        assertTrue(queue.isEmpty())
    }

    @Test
    fun anotherRingingTimerKeepsRepeating() {
        val ringing = mutableListOf(t(1, "pasta"), t(2, "eggs"))
        val queue = ArrayDeque(listOf(t(1, "pasta"), t(2, "eggs")))
        assertFalse(TimerRinging.dismiss(1, ringing, queue) { it.id })
        assertEquals(listOf(2), ringing.map { it.id })
        assertEquals(listOf(2), queue.map { it.id })
        assertTrue(TimerRinging.dismiss(2, ringing, queue) { it.id })
        assertTrue(queue.isEmpty())
    }

    @Test
    fun dismissingATimerThatIsNotRingingChangesNothing() {
        // Cancel on a running timer's notification: the one that is ringing is untouched.
        val ringing = mutableListOf(t(2))
        val queue = ArrayDeque<TimerManager.Timer>()
        assertFalse(TimerRinging.dismiss(5, ringing, queue) { it.id })
        assertEquals(listOf(2), ringing.map { it.id })
    }

    @Test
    fun nothingRingingReportsStopped() {
        assertTrue(TimerRinging.dismiss(1, mutableListOf<TimerManager.Timer>(), ArrayDeque()) { it.id })
    }

    /**
     * v39 review (2026-10-29): a timer that finished while the user was mid-sentence (or the
     * assistant mid-reply) was held, then cleared by the words of that same turn before it was
     * ever said. Words answer only timers already spoken.
     */
    @Test
    fun wordsBeforeTheTimerWasSpokenLeaveItQueued() {
        val ringing = mutableListOf(t(1, "pasta"))
        val queue = ArrayDeque(listOf(t(1, "pasta")))
        val announced = mutableSetOf<Int>()
        val answered = TimerRinging.acknowledge(ringing, queue, announced, stopSaid = false) { it.id }
        assertTrue(answered.isEmpty())
        assertEquals(listOf(1), ringing.map { it.id })
        assertEquals(listOf(1), queue.map { it.id })
    }

    @Test
    fun wordsAfterTheTimerWasSpokenAnswerIt() {
        val ringing = mutableListOf(t(1, "pasta"))
        val queue = ArrayDeque<TimerManager.Timer>()   // spoken: off the queue, waiting for a repeat
        val announced = mutableSetOf(1)
        val answered = TimerRinging.acknowledge(ringing, queue, announced, stopSaid = false) { it.id }
        assertEquals(listOf(1), answered.map { it.id })
        assertTrue(ringing.isEmpty() && announced.isEmpty())
    }

    /** "Stop" after the alarm tone answers every ringing timer, spoken or not. */
    @Test
    fun stopAfterTheToneAnswersTimersNotSpokenYet() {
        val ringing = mutableListOf(t(1, "pasta"), t(2, "eggs"))
        val queue = ArrayDeque(listOf(t(2, "eggs")))
        val announced = mutableSetOf(1)
        val answered = TimerRinging.acknowledge(ringing, queue, announced, stopSaid = true) { it.id }
        assertEquals(listOf(1, 2), answered.map { it.id })
        assertTrue(ringing.isEmpty() && queue.isEmpty() && announced.isEmpty())
    }

    @Test
    fun onlyTheSpokenOneIsAnsweredWhenTwoAreRinging() {
        val ringing = mutableListOf(t(1, "pasta"), t(2, "eggs"))
        val queue = ArrayDeque(listOf(t(2, "eggs")))
        val announced = mutableSetOf(1)
        val answered = TimerRinging.acknowledge(ringing, queue, announced, stopSaid = false) { it.id }
        assertEquals(listOf(1), answered.map { it.id })
        assertEquals(listOf(2), ringing.map { it.id })
        assertEquals(listOf(2), queue.map { it.id })
    }

    @Test
    fun dismissFromTheNotificationAlsoForgetsThatItWasSpoken() {
        val ringing = mutableListOf(t(1))
        val announced = mutableSetOf(1)
        assertTrue(TimerRinging.dismiss(1, ringing, ArrayDeque(), announced) { it.id })
        assertTrue(announced.isEmpty())
    }

    /**
     * Both ways for the words that count as "stop" for a timer not spoken yet. "Okay" and
     * "thanks" are Dismiss words for a timer already spoken, but said to the assistant mid-reply
     * they must not clear one unheard (2026-10-29 review).
     */
    @Test
    fun onlyTheStopFamilyAnswersAnUnspokenTimer() {
        for (s in listOf("stop", "Stop it", "got it", "Got it.", "stop the alarm", "dismiss", "Hey Isaac, stop", "stop please"))
            assertTrue(s, TimerCommand.isStopAlarm(s))
        for (s in listOf("okay", "ok", "thanks", "thank you", "done", "on it", "stop the music and tell me about the weather",
            "okay what time is my meeting", "thanks for the recipe", "got it, now what", ""))
            assertFalse(s, TimerCommand.isStopAlarm(s))
    }

    /** Runs the ack the way the service does: the stop predicate, not the wider Dismiss set. */
    private fun ack(said: String, ringing: MutableList<TimerManager.Timer>, queue: ArrayDeque<TimerManager.Timer>, announced: MutableSet<Int>) =
        TimerRinging.acknowledge(ringing, queue, announced, TimerCommand.isStopAlarm(said)) { it.id }

    @Test
    fun okayLeavesAnUnspokenTimerQueuedButStopAnswersIt() {
        fun fresh() = Triple(mutableListOf(t(1, "pasta")), ArrayDeque(listOf(t(1, "pasta"))), mutableSetOf<Int>())
        val (r1, q1, a1) = fresh()
        assertTrue(ack("okay", r1, q1, a1).isEmpty())
        assertEquals(listOf(1), q1.map { it.id })
        val (r2, q2, a2) = fresh()
        assertEquals(listOf(1), ack("stop", r2, q2, a2).map { it.id })
        assertTrue(r2.isEmpty() && q2.isEmpty())
    }

    @Test
    fun anySpokenTimerIsStillAnsweredByAnyWords() {
        val ringing = mutableListOf(t(1, "pasta"))
        val answered = ack("okay thanks", ringing, ArrayDeque(), mutableSetOf(1))
        assertEquals(listOf(1), answered.map { it.id })
    }

    /** The repeats ran out while a held turn kept the timer queued: it must not be spoken over the ringing notification. */
    @Test
    fun escalatingToTheRingClearsTheQueueAndTheSpokenMark() {
        val ringing = mutableListOf(t(1, "pasta"), t(2, "eggs"))
        val queue = ArrayDeque(listOf(t(1, "pasta"), t(3, "other")))
        val announced = mutableSetOf(1, 2)
        val toRing = TimerRinging.escalate(ringing, queue, announced) { it.id }
        assertEquals(listOf(1, 2), toRing.map { it.id })
        assertTrue(ringing.isEmpty())
        // Only the ringing ones leave the queue; a different timer still waits to be said.
        assertEquals(listOf(3), queue.map { it.id })
        assertTrue(announced.isEmpty())
    }

    @Test
    fun escalatingWithNothingRingingChangesNothing() {
        val queue = ArrayDeque(listOf(t(3)))
        assertTrue(TimerRinging.escalate(mutableListOf<TimerManager.Timer>(), queue, mutableSetOf()) { it.id }.isEmpty())
        assertEquals(1, queue.size)
    }
}

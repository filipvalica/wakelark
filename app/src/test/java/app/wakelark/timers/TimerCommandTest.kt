package app.wakelark.timers

import app.wakelark.timers.TimerCommand.Cancel
import app.wakelark.timers.TimerCommand.Query
import app.wakelark.timers.TimerCommand.Set
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimerCommandTest {
    private fun p(s: String) = TimerCommand.parse(s)
    private val min = 60_000L

    @Test
    fun setTimers() {
        assertEquals(Set(20 * min, "caulk"), p("set a timer for twenty minutes for the caulk"))
        assertEquals(Set(20 * min, "caulk"), p("Hey Isaac, set a timer for 20 minutes for the caulk."))
        assertEquals(Set(5 * min, null), p("five minute timer"))
        assertEquals(Set(5 * min, "eggs"), p("set a 5-minute timer for the eggs"))
        assertEquals(Set(25 * min, "pasta"), p("pasta timer twenty five minutes"))
        assertEquals(Set(90 * min, null), p("set a timer for an hour and a half"))
        assertEquals(Set(90 * min, null), p("timer for 1 hour 30 minutes"))
        assertEquals(Set(30 * min, null), p("set a timer for half an hour"))
        assertEquals(Set(45_000L, null), p("start a timer for 45 seconds"))
        assertEquals(Set(150_000L, null), p("timer for 2 and a half minutes"))
        assertEquals(Set(10 * min, "flip the steaks", remind = true), p("remind me in ten minutes to flip the steaks"))
    }

    @Test
    fun cancelAllTimersAndTheStopwatchIsOneCommand() {
        // 2026-11-13 18:33:43: went to the assistant, which said it could not do that on the phone.
        val both = Cancel(null, all = true, withStopwatch = true)
        for (said in listOf("delete all timers and stopwatches", "cancel all timers and the stopwatch", "clear all my timers and stopwatch",
            "remove all the timers and the stop watch", "cancel all timers and stopwatches please", "get rid of all timers and the stopwatch", "cancel timers and the stopwatch"))
            assertEquals(said, both, p(said))
        assertEquals(Cancel(null, true), p("cancel all timers"))
        assertNull(p("delete the stopwatch"))
    }

    @Test
    fun theOneReplyForBoth() {
        assertEquals("Cancelled all 2 timers and cleared the stopwatch.", TimerCommand.cancelBothReply(2, true))
        assertEquals("Cancelled 1 timer and cleared the stopwatch.", TimerCommand.cancelBothReply(1, true))
        assertEquals("Cancelled all 3 timers. There is no stopwatch.", TimerCommand.cancelBothReply(3, false))
        assertEquals("Cleared the stopwatch. No timers are running.", TimerCommand.cancelBothReply(0, true))
        assertEquals("No timers are running and there is no stopwatch.", TimerCommand.cancelBothReply(0, false))
    }

    @Test
    fun queryCancelDismiss() {
        assertEquals(Query(null), p("how much time is left"))
        assertEquals(Query("pasta"), p("how long is left on the pasta timer"))
        assertEquals(Query(null), p("what timers are running"))
        assertEquals(Cancel(null, false), p("cancel the timer"))
        assertEquals(Cancel("pasta", false), p("cancel the pasta timer"))
        assertEquals(Cancel(null, true), p("cancel all timers"))
        assertEquals(Cancel(null, false), p("stop the timer"))
        assertEquals(TimerCommand.Dismiss, p("got it"))
        assertEquals(TimerCommand.Dismiss, p("stop"))
        // Missed on the phone, 2026-10-25 21:24-21:31, word for word:
        assertEquals(TimerCommand.Dismiss, p("got it thanks Isaac"))
        assertEquals(Cancel(null, true), p("cancel all timers please"))
        assertEquals(Cancel(null, false, id = 3), p("cancel timer 3"))
        assertEquals(Cancel(null, false, id = 3), p("Hey Isaac, cancel timer three"))
        assertEquals(Query("countdown"), p("how much time is left for the countdown timer"))
        assertEquals(Query(null), p("how many timers do you have live right now"))
        assertEquals(Query(null), p("what timers do you have left"))
    }

    @Test
    fun everythingElseIsForTheAssistant() {
        assertNull(p("twenty minutes for the caulk"))           // no "timer": could be anything
        assertNull(p("how long does it take to boil eggs"))
        assertNull(p("set a timer"))                            // no duration: the assistant asks
        assertNull(p("set a timer for three days"))
        assertNull(p("remind me in two days to call the plumber"))  // over a day: ReminderCommand's, not a timer
        assertNull(p("what's the timer setting on the oven for broil"))
        assertNull(p("cancel"))
        assertNull(p("how long"))                               // a follow-up for the assistant
        assertNull(p("how much time"))
    }

    @Test
    fun spokenDurations() {
        assertEquals("20 minutes", TimerCommand.spoken(20 * min))
        assertEquals("1 hour 30 minutes", TimerCommand.spoken(90 * min))
        assertEquals("45 seconds", TimerCommand.spoken(45_000))
        assertEquals("2 minutes 30 seconds", TimerCommand.spoken(150_000))
        assertEquals("about 12 minutes", TimerCommand.spokenLeft(11 * min + 40_000))
        assertEquals("40 seconds", TimerCommand.spokenLeft(37_000))
    }
}

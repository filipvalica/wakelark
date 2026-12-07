package app.wakelark.timers

import app.wakelark.timers.StopwatchCommand.LAP
import app.wakelark.timers.StopwatchCommand.QUERY
import app.wakelark.timers.StopwatchCommand.RESET
import app.wakelark.timers.StopwatchCommand.START
import app.wakelark.timers.StopwatchCommand.STOP
import app.wakelark.timers.StopwatchManager.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StopwatchCommandTest {
    private fun p(s: String) = StopwatchCommand.parse(s)

    @Test
    fun phrasings() {
        assertEquals(START, p("start the stopwatch"))
        assertEquals(START, p("Hey Isaac, start a stopwatch."))
        assertEquals(START, p("start stop watch"))
        assertEquals(LAP, p("lap"))
        assertEquals(LAP, p("Lap."))
        assertEquals(LAP, p("split"))
        assertEquals(LAP, p("mark a lap please"))
        assertEquals(QUERY, p("how long has the stopwatch been running"))
        assertEquals(QUERY, p("what's the stopwatch at"))
        assertEquals(QUERY, p("check the stopwatch"))
        assertEquals(QUERY, p("stopwatch"))
        assertEquals(STOP, p("stop the stopwatch"))
        assertEquals(STOP, p("stop stopwatch thanks"))
        assertEquals(RESET, p("reset the stopwatch"))
    }

    @Test
    fun deleteWordsClearTheStopwatch() {
        // 2026-11-13 18:35: "delete the stopwatch" fell to STOP and said it was not running.
        for (said in listOf("delete the stopwatch", "remove the stopwatch", "clear the stopwatch", "get rid of the stopwatch", "delete stopwatch please", "Delete my stop watch."))
            assertEquals(said, StopwatchCommand.CLEAR, p(said))
        assertEquals(RESET, p("restart the stopwatch"))
        assertNull(p("delete all timers and stopwatches"))
    }

    @Test
    fun clearForgetsALapsStoppedOrRunningStopwatch() {
        val running = State(startedAt = 0L, laps = listOf(5_000L))
        StopwatchManager.apply(running, StopwatchCommand.CLEAR, 9_000).let {
            assertEquals(State(), it.first); assertEquals("Stopwatch cleared.", it.second)
        }
        StopwatchManager.apply(State(stoppedElapsedMs = 4_000L), StopwatchCommand.CLEAR, 9_000).let { assertEquals(State(), it.first) }
        assertEquals("There is no stopwatch to clear.", StopwatchManager.apply(State(), StopwatchCommand.CLEAR, 9_000).second)
    }

    @Test
    fun leavesOtherCommandsAlone() {
        assertNull(p("stop"))                    // dismisses a ringing timer
        assertNull(p("how long"))                // a follow-up for the assistant
        assertNull(p("stop the timer"))
        assertNull(p("pause"))
        assertNull(p("what's the best stopwatch app for running laps"))
        assertNull(p("lap pool hours near me"))
        // And the timer parser does not take stopwatch phrases.
        assertNull(TimerCommand.parse("stop the stopwatch"))
        assertNull(TimerCommand.parse("start the stopwatch"))
    }

    @Test
    fun spokenElapsed() {
        assertEquals("4.3 seconds", StopwatchCommand.spoken(4_320))
        assertEquals("1 second", StopwatchCommand.spoken(1_020))
        assertEquals("12 seconds", StopwatchCommand.spoken(12_900))
        assertEquals("1 minute 12 seconds", StopwatchCommand.spoken(72_400))
        assertEquals("2 hours 5 minutes 3 seconds", StopwatchCommand.spoken(7_503_000))
        assertEquals("24 hours", StopwatchCommand.spoken(StopwatchCommand.MAX_MS))
    }

    @Test
    fun startLapStop() {
        var s = State()
        var say: String
        StopwatchManager.apply(s, START, 1_000).let { s = it.first; say = it.second }
        assertEquals("Stopwatch started.", say)
        StopwatchManager.apply(s, LAP, 61_000).let { s = it.first; say = it.second }
        assertEquals("Lap 1: 1 minute.", say)
        StopwatchManager.apply(s, LAP, 91_000).let { s = it.first; say = it.second }
        assertEquals("Lap 2: 30 seconds. Total 1 minute 30 seconds.", say)
        StopwatchManager.apply(s, START, 95_000).let { say = it.second }
        assertTrue(say.startsWith("The stopwatch is already running"))
        StopwatchManager.apply(s, STOP, 121_000).let { s = it.first; say = it.second }
        assertEquals("Stopwatch stopped at 2 minutes. 3 laps.", say)
        assertFalse(s.running)
        assertEquals("The stopwatch stopped at 2 minutes.", StopwatchManager.apply(s, QUERY, 500_000).second)
        assertEquals("The stopwatch isn't running.", StopwatchManager.apply(s, LAP, 500_000).second)
    }

    @Test
    fun stopsItselfAfterADay() {
        val s = State(startedAt = 0)
        assertEquals(StopwatchCommand.MAX_MS, s.elapsed(StopwatchCommand.MAX_MS + 3_600_000))
        val (after, say) = StopwatchManager.apply(s, QUERY, StopwatchCommand.MAX_MS + 3_600_000)
        assertEquals("It stopped itself after 24 hours.", say)
        assertFalse(after.running)
        assertEquals("It stopped itself after 24 hours.", StopwatchManager.apply(s, STOP, StopwatchCommand.MAX_MS + 1).second)
        assertEquals("23 hours 59 minutes 59 seconds on the stopwatch.", StopwatchManager.apply(s, QUERY, StopwatchCommand.MAX_MS - 1_000).second)
    }
}

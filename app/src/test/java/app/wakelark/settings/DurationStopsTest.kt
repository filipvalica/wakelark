package app.wakelark.settings

import app.wakelark.camera.WatchPolicy
import app.wakelark.service.KeepListening
import app.wakelark.service.SleepTimer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DurationStopsTest {
    private val all = with(DurationStops) {
        listOf(API_TIMEOUT_S, ANSWER_PAUSE_S, KEEP_LISTENING_S, WATCH_INTERVAL_S, HELD_REPLY_MIN, SLEEP_TIMER_MIN, ALARM_MIN)
    }

    @Test fun everyListIsShortAndRising() = all.forEach { s ->
        assertTrue(s.toString(), s.size in 5..10)
        assertTrue(s.toString(), s.zipWithNext().all { (a, b) -> b > a })
    }

    @Test fun everyListSpansItsSettingsRangeAndHoldsTheDefault() {
        fun spans(s: List<Float>, lo: Int, hi: Int, default: Int) {
            assertEquals(lo.toFloat(), s.first()); assertEquals(hi.toFloat(), s.last()); assertTrue(default.toFloat() in s)
        }
        spans(DurationStops.API_TIMEOUT_S, 5, 60, 30)
        spans(DurationStops.KEEP_LISTENING_S, KeepListening.MIN_SECONDS, KeepListening.MAX_SECONDS, KeepListening.DEFAULT_SECONDS)
        spans(DurationStops.WATCH_INTERVAL_S, WatchPolicy.MIN_INTERVAL_S, WatchPolicy.MAX_INTERVAL_S, WatchPolicy.DEFAULT_INTERVAL_S)
        spans(DurationStops.HELD_REPLY_MIN, SettingsManager.HELD_RANGE.first, SettingsManager.HELD_RANGE.last, 15)
        spans(DurationStops.SLEEP_TIMER_MIN, SleepTimer.MIN_MINUTES, SleepTimer.MAX_MINUTES, SleepTimer.DEFAULT_MINUTES)
        spans(DurationStops.ALARM_MIN, SettingsManager.SNOOZE_RANGE.first, SettingsManager.SNOOZE_RANGE.last, 10)
        spans(DurationStops.ALARM_MIN, SettingsManager.RING_RANGE.first, SettingsManager.RING_RANGE.last, 10)
    }

    @Test fun thePatiencePresetsAreStopsOfTheAnswerPause() = Patience.entries.forEach {
        assertTrue(it.name, it.answerPauseMs / 1000f in DurationStops.ANSWER_PAUSE_S)
    }

    @Test fun aSavedValueBetweenStopsShowsAtTheNearest() {
        val s = DurationStops.WATCH_INTERVAL_S
        assertEquals(0, DurationStops.nearest(s, 12f))
        assertEquals(3, DurationStops.nearest(s, 33f))
        assertEquals(5, DurationStops.nearest(s, 75f))
        assertEquals(0, DurationStops.nearest(s, 1f))
    }
}

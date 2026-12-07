package app.wakelark.alarms

import app.wakelark.alarms.PendingClockAlarms.Entry
import org.junit.Assert.assertEquals
import org.junit.Test

/** v58: the old queue for the Clock app is forgotten, never added to it; the own alarms stay. */
class PendingClockAlarmsTest {
    private val e1 = Entry(1, 7, 0, "wake", 2_000_000L)
    private val e2 = Entry(2, 6, 30, null, 3_000_000L)

    @Test fun roundTrip() {
        assertEquals(listOf(e1, e2), PendingClockAlarms.parse(PendingClockAlarms.toJson(listOf(e1, e2))))
        assertEquals(emptyList<Entry>(), PendingClockAlarms.parse("not json"))
        assertEquals(emptyList<Entry>(), PendingClockAlarms.parse(null))
    }

    @Test fun anAlarmThatStillExistsStaysAnOwnAlarm() {
        val m = PendingClockAlarms.migrate(listOf(e1, e2), listOf(1 to 2_000_000L, 2 to 3_000_000L), nowMs = 1_000_000L)
        assertEquals(listOf(e1, e2), m.stay)
        assertEquals(emptyList<Entry>(), m.gone)
    }

    @Test fun aCancelledPastOrReusedIdIsOnlyForgotten() {
        // 1 was cancelled by voice, 2's id now belongs to a different alarm, 3 has already rung
        val e3 = Entry(3, 5, 0, null, 500_000L)
        val m = PendingClockAlarms.migrate(listOf(e1, e2, e3), listOf(2 to 9_000_000L, 3 to 500_000L), nowMs = 1_000_000L)
        assertEquals(emptyList<Entry>(), m.stay)
        assertEquals(listOf(e1, e2, e3), m.gone)
    }

    @Test fun anEmptyOrUnreadableQueueMigratesToNothing() {
        assertEquals(emptyList<Entry>(), PendingClockAlarms.migrate(PendingClockAlarms.parse("garbage"), emptyList(), 0L).stay)
        assertEquals(emptyList<Entry>(), PendingClockAlarms.migrate(emptyList(), listOf(1 to 5L), 0L).gone)
    }
}

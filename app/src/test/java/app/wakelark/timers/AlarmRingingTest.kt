package app.wakelark.timers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmRingingTest {
    @Test
    fun onlyAlarmsWhoseNotificationIsStillPostedCountAsRinging() {
        // Alarm 1 was tapped away (notification gone, delete intent never sent); alarm 2 still rings.
        assertEquals(listOf(2), TimerManager.stillRinging(listOf(1, 2), setOf(7002, 7500)))
        assertEquals(emptyList<Int>(), TimerManager.stillRinging(listOf(1), emptySet()))
        assertEquals(emptyList<Int>(), TimerManager.stillRinging(emptyList(), setOf(7001)))
    }
}

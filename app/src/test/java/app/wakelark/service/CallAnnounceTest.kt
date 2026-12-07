package app.wakelark.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallAnnounceTest {
    @Test fun callAnsweredDuringTheAnnouncement() {
        assertTrue(CallAnnounce.answeredDuringLine(true, CallAnnounce.MODE_IN_CALL))
        assertFalse(CallAnnounce.answeredDuringLine(false, CallAnnounce.MODE_IN_CALL))
        assertFalse(CallAnnounce.answeredDuringLine(true, 1))   // MODE_RINGTONE
        assertFalse(CallAnnounce.answeredDuringLine(true, 3))   // MODE_IN_COMMUNICATION is the app's own headset mode
    }

    @Test fun theSameRingIsAnnouncedOnce() {
        assertFalse(CallAnnounce.alreadyAnnounced(1_000L, 0L, true))          // never announced
        assertTrue(CallAnnounce.alreadyAnnounced(30_000L, 1_000L, true))
        assertFalse(CallAnnounce.alreadyAnnounced(61_000L, 1_000L, true))     // a minute later
        assertFalse(CallAnnounce.alreadyAnnounced(30_000L, 1_000L, false))    // not ringing now
        assertFalse(CallAnnounce.alreadyAnnounced(500L, 1_000L, true))        // clock stepped back
    }
}

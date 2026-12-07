package app.wakelark.audio

import app.wakelark.audio.VoipDetector.Own
import app.wakelark.audio.VoipDetector.Snapshot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoipDetectorTest {
    @Test fun nothingOpenIsNoCall() {
        assertFalse(VoipDetector.foreignCall(Snapshot(0, 0), Own(0, false)))
    }

    @Test fun theAppsOwnBargeInMicIsNotACall() {
        // On the speaker the barge-in listener records with the same source, and the app's voice plays with the same usage.
        assertFalse(VoipDetector.foreignCall(Snapshot(1, 1), Own(1, true)))
        assertFalse(VoipDetector.foreignCall(Snapshot(1, 0), Own(1, false)))
        assertFalse(VoipDetector.foreignCall(Snapshot(1, 1), Own(1, false)))
    }

    @Test fun anotherAppRecordingAndPlayingIsACall() {
        assertTrue(VoipDetector.foreignCall(Snapshot(1, 1), Own(0, false)))
        assertTrue(VoipDetector.foreignCall(Snapshot(2, 1), Own(1, false)))
    }

    @Test fun aCallIsSeenWhileTheAppSpeaksToo() {
        // Playback counts are the app's own then; the extra recording session is what shows the call.
        assertTrue(VoipDetector.foreignCall(Snapshot(2, 2), Own(1, true)))
        assertTrue(VoipDetector.foreignCall(Snapshot(1, 1), Own(0, true)))
    }

    @Test fun anAppRecordingInSilenceIsNotACallYet() {
        // Recording with that source but nothing from the far end: a muted idle app, not a call.
        assertFalse(VoipDetector.foreignCall(Snapshot(1, 0), Own(0, false)))
    }

    @Test fun twoLooksStartItAndThreeQuietOnesStopIt() {
        val w = VoipDetector.Watch()
        assertFalse(w.look(true))
        assertTrue(w.look(true))
        assertTrue(w.look(false))
        assertTrue(w.look(false))
        assertFalse(w.look(false))
    }

    @Test fun aBlipInEitherDirectionIsIgnored() {
        val w = VoipDetector.Watch()
        assertFalse(w.look(true))
        assertFalse(w.look(false))
        assertFalse(w.look(true))
        assertTrue(w.look(true))
        assertTrue(w.look(false))
        assertTrue(w.look(true))
        assertTrue(w.look(false))
        assertTrue(w.look(false))
        assertFalse(w.look(false))
    }
}

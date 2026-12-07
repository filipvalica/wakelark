package app.wakelark.audio

import android.media.AudioManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallStateTest {
    @Test
    fun callModes() {
        assertTrue(CallState.isCallMode(AudioManager.MODE_IN_CALL, appHoldsHeadset = false))
        assertTrue(CallState.isCallMode(AudioManager.MODE_IN_CALL, appHoldsHeadset = true))
        assertTrue(CallState.isCallMode(AudioManager.MODE_RINGTONE, appHoldsHeadset = false))
        // A VoIP call is a call; the app's own headset hold is not.
        assertTrue(CallState.isCallMode(AudioManager.MODE_IN_COMMUNICATION, appHoldsHeadset = false))
        assertFalse(CallState.isCallMode(AudioManager.MODE_IN_COMMUNICATION, appHoldsHeadset = true))
        assertFalse(CallState.isCallMode(AudioManager.MODE_NORMAL, appHoldsHeadset = false))
    }
}

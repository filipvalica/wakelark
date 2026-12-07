package app.wakelark.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeldReplyRulesTest {
    @Test fun autoResumeOnlyForATalkOverHold() {
        assertTrue(HeldReplyRules.mayAutoResume(hasHeldReply = true, pausedByUser = false))
        assertFalse(HeldReplyRules.mayAutoResume(hasHeldReply = true, pausedByUser = true))
        assertFalse(HeldReplyRules.mayAutoResume(hasHeldReply = false, pausedByUser = false))
        assertFalse(HeldReplyRules.mayAutoResume(hasHeldReply = false, pausedByUser = true))
    }

    @Test fun streamEndedWhenDoneOrWhenTheJobIsGone() {
        assertTrue(HeldReplyRules.streamEnded(heldStreamDone = true, streamJobActive = true))
        assertTrue(HeldReplyRules.streamEnded(heldStreamDone = false, streamJobActive = false))
        assertFalse(HeldReplyRules.streamEnded(heldStreamDone = false, streamJobActive = true))
        assertTrue(HeldReplyRules.streamEnded(heldStreamDone = true, streamJobActive = false))
    }
}

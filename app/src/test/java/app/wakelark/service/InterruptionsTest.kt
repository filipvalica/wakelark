package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InterruptionsTest {
    @Test fun headsetBackWithinAMinuteResumesOnce() {
        val i = Interruptions()
        i.interrupted(Interruptions.Reason.HEADSET_DROP, 1_000)
        assertTrue(i.headsetBack(1_000 + 59_000, hasHeldReply = true))
        assertFalse(i.headsetBack(1_000 + 59_500, hasHeldReply = true))
    }

    @Test fun headsetBackTooLateDoesNot() {
        val i = Interruptions()
        i.interrupted(Interruptions.Reason.HEADSET_DROP, 0)
        assertFalse(i.headsetBack(Interruptions.HEADSET_WINDOW_MS + 1, hasHeldReply = true))
        assertNull(i.reason)
    }

    @Test fun headsetBackWithNothingHeldDoesNot() {
        val i = Interruptions()
        i.interrupted(Interruptions.Reason.HEADSET_DROP, 0)
        assertFalse(i.headsetBack(5_000, hasHeldReply = false))
    }

    @Test fun earbudsOutNeverResumesByItself() {
        val i = Interruptions()
        i.interrupted(Interruptions.Reason.HEADSET_OUT, 0)
        assertFalse(i.headsetBack(2_000, hasHeldReply = true))
        assertEquals(Interruptions.Reason.HEADSET_OUT, i.reason)
    }

    @Test fun textHandledResumesOnlyForTheTextReason() {
        val i = Interruptions()
        assertFalse(i.textHandled(true))
        i.interrupted(Interruptions.Reason.TEXT, 0)
        assertFalse(i.callEnded(true))
        assertTrue(i.textHandled(true))
        assertFalse(i.textHandled(true))
    }

    @Test fun textHandledWithTheReplyGoneDoesNotResume() {
        val i = Interruptions()
        i.interrupted(Interruptions.Reason.TEXT, 0)
        assertFalse(i.textHandled(false))
        assertNull(i.reason)
    }

    @Test fun callEndedAsksOnlyWhenSomethingWasHeld() {
        val i = Interruptions()
        i.interrupted(Interruptions.Reason.CALL, 0)
        assertTrue(i.callEnded(true))
        i.interrupted(Interruptions.Reason.CALL, 0)
        assertFalse(i.callEnded(false))
    }

    @Test fun textInterruptsTable() {
        assertTrue(Interruptions.textInterrupts(true, false, 5_000))
        assertFalse(Interruptions.textInterrupts(true, true, 5_000))   // the user said pause
        assertFalse(Interruptions.textInterrupts(false, false, 5_000))
        assertFalse(Interruptions.textInterrupts(true, false, 61_000)) // old hold
    }

    @Test fun carryOnAnswers() {
        for (s in listOf("yes", "Yeah", "yes please", "sure", "okay", "carry on", "continue", "go ahead", "yes carry on", "keep going")) assertEquals(s, CarryOnAnswer.Answer.YES, CarryOnAnswer.parse(s))
        for (s in listOf("no", "nope", "no thanks", "not now", "never mind", "stop")) assertEquals(s, CarryOnAnswer.Answer.NO, CarryOnAnswer.parse(s))
        for (s in listOf("", "what time is it", "set a timer for five minutes", "yes and also text sam that I am late")) assertNull(s, CarryOnAnswer.parse(s))
    }

    @Test fun carryOnLineHasNoEmDash() = assertFalse(Interruptions.CARRY_ON_LINE.contains('—'))
}

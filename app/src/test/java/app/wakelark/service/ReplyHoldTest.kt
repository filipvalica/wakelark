package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyHoldTest {
    @Test
    fun resumeForms() {
        assertEquals(ReplyHold.RESUME, ReplyHold.parse("resume"))
        assertEquals(ReplyHold.RESUME, ReplyHold.parse("Okay, keep going."))
        assertEquals(ReplyHold.RESUME, ReplyHold.parse("sorry go on"))
        // 2026-10-28 20:10, after a sip from a cup stopped the reply.
        assertEquals(ReplyHold.RESUME, ReplyHold.parse("sorry I didn't say anything but you caught some audio from me drinking from a cup keep going"))
    }

    @Test
    fun pauseForms() {
        assertEquals(ReplyHold.PAUSE, ReplyHold.parse("pause"))
        assertEquals(ReplyHold.PAUSE, ReplyHold.parse("hold on a second"))
        assertEquals(ReplyHold.PAUSE, ReplyHold.parse("wait"))
        // 2026-11-10 11:46:50 (v60 car): heard this way over a reply, then sent to the assistant.
        assertEquals(ReplyHold.PAUSE, ReplyHold.parse("stop stop stop stop"))
        // 2026-11-07 17:22:14.
        assertEquals(ReplyHold.PAUSE, ReplyHold.parse("please stop"))
        assertEquals(ReplyHold.PAUSE, ReplyHold.parse("Okay, stop it."))
        assertEquals(ReplyHold.PAUSE, ReplyHold.parse("stop talking"))
    }

    @Test
    fun newQuestionsAreNotCommands() {
        assertNull(ReplyHold.parse("continue the timer"))
        assertNull(ReplyHold.parse("what does pause mean in music"))
        assertNull(ReplyHold.parse("yeah I understood"))
        assertNull(ReplyHold.parse("go on and tell me about the weather tomorrow"))
        assertNull(ReplyHold.parse(""))
    }

    @Test
    fun blockedReplySentencesGoAfterANewHoldAndAreNotLoggedTwice() {
        val log = listOf("One.", "Two.", "Three.")
        val held = mutableListOf("Two.")
        // "Still working on it." was a filler: never in the reply log, so it is not kept.
        assertTrue(ReplyHold.addBlocked(held, listOf("Three.", "Still working on it."), log, holdExisted = false))
        assertEquals(listOf("Two.", "Three."), held)
        assertEquals(3, log.size)
    }

    @Test
    fun blockedSentencesGoFirstWhenAHoldAlreadyExisted() {
        val held = mutableListOf("Three.")
        assertTrue(ReplyHold.addBlocked(held, listOf("Two."), listOf("One.", "Two.", "Three."), holdExisted = true))
        assertEquals(listOf("Two.", "Three."), held)
    }

    @Test
    fun onlyFillersBlockedKeepsNothing() {
        val held = mutableListOf<String>()
        assertFalse(ReplyHold.addBlocked(held, listOf("Still working on it."), listOf("One."), holdExisted = false))
        assertEquals(emptyList<String>(), held)
    }
}

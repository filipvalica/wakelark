package app.wakelark.service

import app.wakelark.audio.CueRes
import app.wakelark.settings.CueRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationRulesTest {
    @Test fun phoneActionReopensOnlyWithKeepListeningInAConversation() {
        // keep listening, voice mode -> next
        val table = listOf(
            Triple(true, true, PhoneControlEnd.Next.REOPEN),
            Triple(true, false, PhoneControlEnd.Next.END),
            Triple(false, true, PhoneControlEnd.Next.END),
            Triple(false, false, PhoneControlEnd.Next.END),
        )
        for ((keep, voice, want) in table) assertEquals("keep=$keep voice=$voice", want, PhoneControlEnd.next(keep, voice))
    }

    @Test fun theDoneSoundIsNotAListeningCue() {
        val done = CueRes.id(PhoneControlEnd.DONE_CUE)
        assertTrue("done_tone has a resource", done != 0)
        for (name in CueRole.WAKE.choices) assertNotEquals("done sound equals $name", CueRes.id(name), done)
        for (name in CueRole.END.choices + CueRole.STT_ACCEPTED.choices) assertNotEquals(name, CueRes.id(name), done)
    }

    @Test fun declinedTextTable() {
        // declined, heldReply, keepListening, voiceMode -> next
        data class Row(val declined: Boolean, val held: Boolean, val keep: Boolean, val voice: Boolean, val want: TextDeclineEnd.Next)
        val table = listOf(
            Row(true, true, true, true, TextDeclineEnd.Next.RESUME_HELD),
            Row(true, true, false, true, TextDeclineEnd.Next.RESUME_HELD),
            Row(true, false, true, true, TextDeclineEnd.Next.REOPEN),
            Row(true, false, false, true, TextDeclineEnd.Next.END),
            Row(true, false, true, false, TextDeclineEnd.Next.END),
            Row(false, false, true, true, TextDeclineEnd.Next.END),   // "cancel" / "stop": today's behaviour
            Row(false, true, true, true, TextDeclineEnd.Next.END),
        )
        for (r in table) assertEquals(r.toString(), r.want, TextDeclineEnd.next(r.declined, r.held, r.keep, r.voice))
    }
}

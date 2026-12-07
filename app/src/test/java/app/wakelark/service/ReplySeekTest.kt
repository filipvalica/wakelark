package app.wakelark.service

import app.wakelark.media.MediaCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReplySeekTest {
    @Test
    fun aPromotedPartialNeverMovesTheReply() {
        // 2026-11-13 18:29:33: a blank final, the partial "rewind" promoted, the reply replayed from sentence 0.
        assertEquals(false, ReplySeek.mayRun(fromPromotedPartial = true))
        assertEquals(true, ReplySeek.mayRun(fromPromotedPartial = false))
        // The words still parse as a seek, so the caller can tell "hold it" from "not a seek at all".
        assertEquals(ReplySeek.Back(30), ReplySeek.claimsFor("rewind", held = true, finishedInFollowUp = false))
    }

    @Test
    fun backForms() {
        assertEquals(ReplySeek.Back(30), ReplySeek.parse("go back"))
        assertEquals(ReplySeek.Back(30), ReplySeek.parse("Rewind."))
        assertEquals(ReplySeek.Back(30), ReplySeek.parse("go back 30 seconds"))
        assertEquals(ReplySeek.Back(30), ReplySeek.parse("go back thirty seconds please"))
        assertEquals(ReplySeek.Back(10), ReplySeek.parse("back ten seconds"))
        assertEquals(ReplySeek.Back(60), ReplySeek.parse("rewind a minute"))
        assertEquals(ReplySeek.Back(ReplySeek.REPEAT_SECONDS), ReplySeek.parse("repeat that"))
        assertEquals(ReplySeek.Back(ReplySeek.REPEAT_SECONDS), ReplySeek.parse("Hey Isaac, say that again"))
        assertEquals(ReplySeek.Back(ReplySeek.REPEAT_SECONDS), ReplySeek.parse("sorry can you repeat that"))
    }

    @Test
    fun forwardForms() {
        assertEquals(ReplySeek.Forward(30), ReplySeek.parse("skip ahead"))
        assertEquals(ReplySeek.Forward(30), ReplySeek.parse("skip that"))
        assertEquals(ReplySeek.Forward(30), ReplySeek.parse("skip"))
        assertEquals(ReplySeek.Forward(30), ReplySeek.parse("next"))
        assertEquals(ReplySeek.Forward(30), ReplySeek.parse("skip ahead 30 seconds"))
        assertEquals(ReplySeek.Forward(120), ReplySeek.parse("skip ahead two minutes"))
    }

    @Test
    fun startForms() {
        assertEquals(ReplySeek.Start, ReplySeek.parse("go back to the start"))
        assertEquals(ReplySeek.Start, ReplySeek.parse("start over"))
        assertEquals(ReplySeek.Start, ReplySeek.parse("from the beginning please"))
    }

    @Test
    fun sentencesAreNotSeeks() {
        assertNull(ReplySeek.parse("go back to the store and get milk"))
        assertNull(ReplySeek.parse("what's next on my calendar"))
        assertNull(ReplySeek.parse("skip the meeting with Sam tomorrow"))
        assertNull(ReplySeek.parse("repeat the reminder every day"))
        assertNull(ReplySeek.parse("next track"))
        assertNull(ReplySeek.parse("previous track"))
        assertNull(ReplySeek.parse("keep going"))
        assertNull(ReplySeek.parse("pause"))
        assertNull(ReplySeek.parse(""))
    }

    /** The collision with the player's commands: the reply wins only while one is active. */
    @Test
    fun replyWinsOnlyWhileActive() {
        for (said in listOf("go back 30 seconds", "go back", "rewind", "skip", "skip ahead")) {
            val asMedia = MediaCommand.parse(said)
            assert(asMedia != null) { "'$said' should also be a media command" }
            assert(ReplySeek.claims(said, replyActive = true) != null) { "'$said' should seek the reply while one is active" }
            assertNull("'$said' must be left to the player with no reply", ReplySeek.claims(said, replyActive = false))
        }
        // Words naming a track always mean the player.
        assertNull(ReplySeek.claims("previous track", replyActive = true))
        assertEquals(MediaCommand.PREVIOUS, MediaCommand.parse("previous track"))
        // None of the seeks may be read as resume or pause by the held-reply rule.
        for (said in listOf("go back", "skip", "next", "repeat that", "go back to the start")) assertNull(ReplyHold.parse(said))
    }

    // 150 chars each = 10 s at rate 1.0.
    private val ten = "x".repeat(150)
    private val reply = List(10) { ten }

    @Test
    fun durationFollowsSpeechRate() {
        assertEquals(10_000L, ReplySeek.durationMs(ten, 1.0f))
        assertEquals(5_000L, ReplySeek.durationMs(ten, 2.0f))
    }

    @Test
    fun backThirtySecondsLandsThreeSentencesEarlier() {
        // Interrupted 4 s into sentence 6 (at 64 s): 30 s earlier is 34 s, inside sentence 3.
        assertEquals(3, ReplySeek.target(reply, 6, 4_000L, ReplySeek.Back(30), 1.0f))
        // At the start of sentence 6 (60 s): 30 s earlier is the start of sentence 3.
        assertEquals(3, ReplySeek.target(reply, 6, 0L, ReplySeek.Back(30), 1.0f))
        // Twice the speech rate: 30 s back covers twice as many sentences.
        assertEquals(1, ReplySeek.target(reply, 7, 0L, ReplySeek.Back(30), 2.0f))
    }

    @Test
    fun backStopsAtTheStart() {
        assertEquals(0, ReplySeek.target(reply, 1, 2_000L, ReplySeek.Back(30), 1.0f))
        assertEquals(0, ReplySeek.target(reply, 0, 0L, ReplySeek.Back(30), 1.0f))
    }

    @Test
    fun repeatReplaysTheSentenceItWasSaidOver() {
        // 8 s into sentence 4: ten seconds back is inside sentence 3.
        assertEquals(3, ReplySeek.target(reply, 4, 8_000L, ReplySeek.Back(10), 1.0f))
        // Once the whole reply has been said, "go back" counts from the end.
        assertEquals(7, ReplySeek.target(reply, reply.size, 0L, ReplySeek.Back(30), 1.0f))
    }

    @Test
    fun forwardSkipsAboutThirtySecondsAndAlwaysMovesOn() {
        assertEquals(5, ReplySeek.target(reply, 2, 0L, ReplySeek.Forward(30), 1.0f))
        assertEquals(5, ReplySeek.target(reply, 2, 4_000L, ReplySeek.Forward(30), 1.0f))
        // A long sentence: 30 s ahead is still inside it, but "skip" must not replay it.
        val long = listOf("x".repeat(900), ten, ten)
        assertEquals(1, ReplySeek.target(long, 0, 0L, ReplySeek.Forward(30), 1.0f))
    }

    @Test
    fun forwardPastTheEnd() {
        assertEquals(reply.size, ReplySeek.target(reply, 8, 0L, ReplySeek.Forward(30), 1.0f))
        assertEquals(reply.size, ReplySeek.target(reply, reply.size, 0L, ReplySeek.Forward(30), 1.0f))
    }

    @Test
    fun startGoesToTheFirstSentence() {
        assertEquals(0, ReplySeek.target(reply, 9, 5_000L, ReplySeek.Start, 1.0f))
        assertEquals(0, ReplySeek.target(emptyList(), 0, 0L, ReplySeek.Back(30), 1.0f))
    }

    @Test
    fun aFinishedReplyKeepsOnlyBackAndStart() {
        // Held or paused: every seek word belongs to the reply.
        assertEquals(ReplySeek.Forward(30), ReplySeek.claimsFor("skip ahead", held = true, finishedInFollowUp = false))
        // Finished, reply window open: back and start only; "skip" goes to the player.
        assertEquals(ReplySeek.Back(30), ReplySeek.claimsFor("go back", held = false, finishedInFollowUp = true))
        assertEquals(ReplySeek.Start, ReplySeek.claimsFor("start over", held = false, finishedInFollowUp = true))
        assertEquals(null, ReplySeek.claimsFor("skip", held = false, finishedInFollowUp = true))
        // No reply: nothing is claimed.
        assertEquals(null, ReplySeek.claimsFor("go back", held = false, finishedInFollowUp = false))
    }
}

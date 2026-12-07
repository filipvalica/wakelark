package app.wakelark.texts

import app.wakelark.texts.TextReplyFlow.State
import app.wakelark.texts.TextReplyFlow.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The default flow (2026-10-29 owner decision): read back who and what, ask "Send it?", send on a spoken yes only. */
class TextConfirmTest {
    private val sent = mutableListOf<Pair<String, String>>()
    private val outcomes = mutableListOf<TextReplyFlow.Outcome>()
    private var yes = true
    private val flow = TextReplyFlow(onOutcome = { _, o -> outcomes += o }, requireYes = { yes }) { t, body -> sent.add(t.sender to body); true }
    private val alex = TextReplyFlow.IncomingText("k1", "Messages", "Alex Morgan", "Are you on your way")
    private val P = TextReplyFlow.PAUSE

    private fun say(s: String) = (flow.handle(s) as Step.Say).text

    /** Offered, read, "yes" for reply, dictated: now at the read-back. */
    private fun toReadBack(draft: String = "leaving in ten minutes"): String {
        flow.add(alex); flow.announceNext(); say("yes"); say("yes")
        return say(draft)
    }

    @Test
    fun readBackNamesTheRecipientAndAsksSendIt() {
        assertEquals("To Alex Morgan: Leaving in ten minutes.${P}Send it?", toReadBack())
        assertEquals(State.SENDING, flow.state)
        assertTrue(flow.awaitingAnswer)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun aSpokenYesSendsAndSaysSentOnly() {
        toReadBack()
        val line = say("send it")
        assertEquals("Sent.", line)
        assertTrue(flow.sentJustNow)
        assertEquals(listOf("Alex Morgan" to "Leaving in ten minutes."), sent)
        // CNF-5: the line after sending never repeats the draft.
        assertFalse(line.contains("Leaving"))
    }

    @Test
    fun theYesAllowlist() {
        for (yesWord in listOf("yes", "yeah", "yes please", "send", "send it", "send that", "go ahead", "okay", "sure", "do it", "sounds good", "yes send it", "affirmative")) {
            sent.clear(); flow.reset()
            toReadBack("on my way")
            assertEquals(yesWord, "Sent.", say(yesWord))
            assertEquals(yesWord, 1, sent.size)
        }
    }

    @Test
    fun nothingElseSends() {
        for (other in listOf("hmm", "okay so anyway", "yes but make it seven pm", "i guess", "what", "wait", "no", "yes I think so maybe", "not yet", "cancel")) {
            sent.clear(); flow.reset()
            toReadBack("on my way")
            val step = flow.handle(other)
            assertTrue(other, step is Step.Cancelled || (step is Step.Say && flow.state != State.IDLE))
            assertTrue(other, sent.isEmpty())
        }
    }

    @Test
    fun cancelStopsWithTheTone() {
        toReadBack()
        assertEquals(Step.Cancelled, flow.handle("cancel"))
        assertEquals(State.IDLE, flow.state)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun changeItAloneRestartsDictation() {
        toReadBack()
        assertEquals("What should I say to Alex?", say("change it"))
        assertEquals(State.DICTATING, flow.state)
        assertEquals("To Alex Morgan: Seven.${P}Send it?", say("seven"))
        assertEquals("Sent.", say("yes"))
        assertEquals(listOf("Alex Morgan" to "Seven."), sent)
    }

    @Test
    fun changeItToWordsReadsBackTheNewOnes() {
        toReadBack()
        assertEquals("To Alex Morgan: Ten minutes.${P}Send it?", say("change it to ten minutes"))
        assertEquals("To Alex Morgan: Seven.${P}Send it?", say("yes but make it seven"))
        assertTrue(sent.isEmpty())
    }

    @Test
    fun silenceCancels() {
        toReadBack()
        assertEquals(Step.Cancelled, flow.silence())
        assertTrue(sent.isEmpty())
    }

    @Test
    fun aBlankAnswerIsAskedAgainOnce() {
        toReadBack()
        assertEquals("Sorry, I didn't catch that. Send it?", flow.repeatQuestion())
        assertNull(flow.repeatQuestion())
    }

    @Test
    fun quickReplyAlsoWaitsForTheYes() {
        flow.add(alex); flow.announceNext()
        assertEquals("To Alex Morgan: Ten minutes out.${P}Send it?", say("reply ten minutes out"))
        assertTrue(sent.isEmpty())
    }

    @Test
    fun theOptInModeStillCountsDown() {
        yes = false
        flow.add(alex); flow.announceNext(); say("yes")
        val step = flow.handle("reply on my way")
        assertEquals("On my way.${P}Sending to Alex.", (step as Step.Countdown).text)
        assertFalse(flow.awaitingAnswer)
        assertEquals("Sent.", (flow.commit() as Step.Say).text)
    }

    @Test
    fun aReactionIsOneLineWithNoQuestion() {
        flow.add(alex.copy(body = "Reacted 👍 to “see you at six”"))
        assertEquals("Alex Morgan reacted with a thumbs up to \"see you at six\".", flow.announceNext())
        assertTrue(flow.announcedReaction)
        assertEquals(State.IDLE, flow.state)
        assertFalse(flow.awaitingAnswer)
        // Heard to the end: reported as read, which is when the app marks it read.
        flow.spoken(completed = true)
        assertEquals(listOf(TextReplyFlow.Outcome.READ), outcomes)
    }

    @Test
    fun aReactionInAGroupNamesTheGroup() {
        flow.add(alex.copy(body = "Reacted ❤️", group = "Book club"))
        assertEquals("Alex Morgan in Book club reacted with a heart.", flow.announceNext())
    }

    @Test
    fun anOrdinaryMessageStillAsksReadIt() {
        flow.add(alex)
        assertEquals("Message from Alex Morgan. Read it?", flow.announceNext())
        assertFalse(flow.announcedReaction)
        assertEquals(State.OFFERED, flow.state)
    }

    @Test
    fun markReadOnlyAfterTheReadFinished() {
        flow.add(alex); flow.announceNext()
        flow.spoken(completed = true)            // the announcement
        say("yes")                               // the read-out
        flow.spoken(completed = false)           // cut off: not reported, so never marked read
        assertEquals(listOf(TextReplyFlow.Outcome.ANNOUNCED), outcomes)
        say("repeat that")
        flow.spoken(completed = true)
        assertEquals(listOf(TextReplyFlow.Outcome.ANNOUNCED, TextReplyFlow.Outcome.READ), outcomes)
    }

    // -- long messages ----------------------------------------------------------------------

    private val words40 = (1..40).joinToString(" ") { "w$it" }
    private val longText = "First sentence has a few words. " + (1..60).joinToString(" ") { "more$it" } + "."

    @Test
    fun fortyWordsAreReadAsTheyAre() {
        flow.add(alex.copy(body = words40)); flow.announceNext()
        val read = say("yes")
        assertEquals("$words40.${P}Reply?", read)
    }

    @Test
    fun longerAsksReadItOrTheGist() {
        flow.add(alex.copy(body = "$words40 w41")); flow.announceNext()
        assertEquals("Read it, or just the gist?", say("yes"))
        assertEquals(State.GIST, flow.state)
        assertTrue(flow.awaitingAnswer)
        assertEquals("$words40 w41.${P}Reply?", say("read it"))
        assertEquals(State.READ, flow.state)
        // Hearing it again does not ask again.
        assertEquals("$words40 w41.${P}Reply?", say("say that again"))
    }

    @Test
    fun theGistIsTheFirstSentence() {
        flow.add(alex.copy(body = longText)); flow.announceNext()
        say("yes")
        assertEquals("First sentence has a few words.${P}Reply?", say("just the gist"))
    }

    @Test
    fun theGistStopsAtTwentyFiveWords() {
        val oneLong = (1..60).joinToString(" ") { "w$it" } + "."
        assertEquals((1..25).joinToString(" ") { "w$it" } + ", and more", TextReplyFlow.gist(oneLong))
        assertEquals("Short one", TextReplyFlow.gist("Short one. Another."))
    }

    @Test
    fun noOrSilenceAtTheGistQuestionCancels() {
        flow.add(alex.copy(body = longText)); flow.announceNext(); say("yes")
        assertEquals(Step.Cancelled, flow.silence())
        flow.add(alex.copy(body = longText, key = "k2")); flow.announceNext(); say("yes")
        assertEquals(Step.Cancelled, flow.handle("no"))
    }

    @Test
    fun aBlankAnswerAtTheGistQuestionAsksAgain() {
        flow.add(alex.copy(body = longText)); flow.announceNext(); say("yes")
        assertEquals("Sorry, I didn't catch that. Read it, or just the gist?", flow.repeatQuestion())
    }

    @Test
    fun theFullReadStopsAtTwoHundredFifty() {
        val huge = (1..400).joinToString(" ") { "w$it" }
        flow.add(alex.copy(body = huge)); flow.announceNext(); say("yes")
        val read = say("read all")
        assertTrue(read.contains(", and more"))
        assertTrue(read.contains("w250,"))
        assertFalse(read.contains("w251"))
    }

    @Test
    fun emojiAndLinksAreSpokenInTheRead() {
        flow.add(alex.copy(body = "On my way 👍 https://example.com/x")); flow.announceNext()
        assertEquals("On my way thumbs up a link.${P}Reply?", say("yes"))
        assertTrue(flow.lastSayHasBody)
        say("yes")
        assertFalse(flow.lastSayHasBody)
    }
}

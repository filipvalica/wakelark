package app.wakelark.texts

import app.wakelark.texts.TextReplyFlow.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextReplyFlowTest {
    private val sent = mutableListOf<Pair<String, String>>()
    // The opt-in countdown mode: these tests cover its wording. The default (a spoken yes) is in TextConfirmTest.
    private val flow = TextReplyFlow(requireYes = { false }) { t, body -> sent.add(t.sender to body); true }
    private val alex = TextReplyFlow.IncomingText("k1", "WhatsApp", "Alex Morgan", "Are you on your way")
    private val P = TextReplyFlow.PAUSE

    private fun say(s: String) = (flow.handle(s) as Step.Say).text
    private fun countdown(s: String) = (flow.handle(s) as Step.Countdown).text

    @Test
    fun announceReadDictateCountdownSend() {
        flow.add(alex)
        assertEquals("Message from Alex Morgan on WhatsApp. Read it?", flow.announceNext())
        assertEquals("Are you on your way.${P}Reply?", say("yes"))
        assertEquals("What should I say to Alex?", say("yes"))
        assertEquals("Leaving in ten minutes.${P}Sending to Alex.", countdown("leaving in ten minutes"))
        assertTrue(sent.isEmpty())
        assertEquals("Sent.", (flow.commit() as Step.Say).text)
        assertEquals(listOf("Alex Morgan" to "Leaving in ten minutes."), sent)
    }

    @Test
    fun replyWithBodyInOneBreath() {
        flow.add(alex); flow.announceNext(); say("read it")
        assertEquals("Ten minutes out.${P}Sending to Alex.", countdown("tell her ten minutes out"))
        assertEquals("Sent.", say("send it"))
    }

    @Test
    fun replyWithoutHearingIt() {
        flow.add(alex); flow.announceNext()
        // 2026-10-27 15:33, word for word: this went to the assistant instead of the sender.
        assertEquals("Okay thank you received.${P}Sending to Alex.", countdown("Just say okay thank you received"))
    }

    @Test
    fun noSilenceAndCancelStopIt() {
        flow.add(alex); flow.announceNext()
        assertEquals(Step.Cancelled, flow.handle("no"))
        flow.add(alex.copy(body = "hello?")); flow.announceNext()
        assertEquals(Step.Cancelled, flow.silence())
        flow.add(alex.copy(body = "dinner?")); flow.announceNext(); say("yes")
        assertEquals(Step.Cancelled, flow.silence())
        flow.add(alex.copy(body = "now?")); flow.announceNext(); say("yes")
        countdown("reply on my way")
        assertEquals(Step.Cancelled, flow.handle("cancel"))
        assertEquals(Step.NotMine, flow.commit())
        flow.add(alex.copy(body = "later?")); flow.announceNext(); say("yes")
        countdown("reply on my way")
        // Any other sentence during the countdown stops it rather than sending.
        assertEquals(Step.Cancelled, flow.handle("actually hold on"))
        assertTrue(sent.isEmpty())
    }

    @Test
    fun changeItDuringTheCountdown() {
        flow.add(alex); flow.announceNext(); say("yes")
        countdown("reply on my way")
        assertEquals("Ten minutes.${P}Sending to Alex.", countdown("change it to ten minutes"))
        flow.commit()
        assertEquals(listOf("Alex Morgan" to "Ten minutes."), sent)
        // "Change it to" cut off at a pause asks again instead of sending nothing.
        flow.add(alex.copy(body = "eta?")); flow.announceNext(); say("yes")
        countdown("reply on my way")
        assertEquals("What should I say to Alex?", say("change it to"))
        // A sentence opening with "okay" is not a go-ahead.
        countdown("soon")
        assertEquals(Step.Cancelled, flow.handle("okay so anyway"))
        assertEquals(1, sent.size)
    }

    @Test
    fun declineAndUnrelatedSpeechGoBackToTheAssistant() {
        flow.add(alex); flow.announceNext()
        assertEquals(Step.NotMine, flow.handle("what's the torque spec for the lug nuts"))
        assertEquals(TextReplyFlow.State.IDLE, flow.state)
        assertEquals(Step.NotMine, flow.handle("what time is it"))
        assertEquals(Step.NotMine, flow.handle("what did she say about the caulk"))
    }

    @Test
    fun aDeclineSetsTheOlderTextsAside() {
        val sam = TextReplyFlow.IncomingText("k2", "Messages", "Sam Lee", "Lunch?")
        val kim = TextReplyFlow.IncomingText("k3", "Signal", "Kim Park", "Call me")
        flow.add(sam); flow.add(kim); flow.add(alex)
        assertTrue(flow.announceNext()!!.startsWith("Message from Alex Morgan"))
        assertEquals(Step.Cancelled, flow.handle("no"))
        // Drive 2026-10-30: the next turn offered the next older text, and the next, after every "no".
        assertEquals(false, flow.hasUnread)
        assertEquals(null, flow.announceNext())
        // Still there when asked for.
        assertTrue(say("read my texts").startsWith("Message from Kim Park"))
        flow.handle("no")
        assertEquals("Lunch?${P}Sending to Sam.", countdown("reply to Sam lunch?"))
    }

    @Test
    fun movingOnSetsTheOlderTextsAsideToo() {
        val sam = TextReplyFlow.IncomingText("k2", "Messages", "Sam Lee", "Lunch?")
        flow.add(sam); flow.add(alex); flow.announceNext()
        assertEquals(Step.NotMine, flow.handle("what's the weather tomorrow"))
        assertEquals(false, flow.hasUnread)
        // A new message in a set-aside conversation is news again.
        flow.add(sam.copy(body = "Still on?"))
        assertEquals(true, flow.hasUnread)
    }

    @Test
    fun readAndReplyToByName() {
        assertEquals("No new messages.", say("any new texts"))
        flow.add(alex)
        assertEquals("Message from Alex Morgan on WhatsApp.${P}Are you on your way.${P}Reply?", say("read my texts"))
        flow.handle("later")
        assertEquals("Be there at six.${P}Sending to Alex.", countdown("reply to Alex be there at six"))
    }

    @Test
    fun longMessagesAreShortened() {
        val long = (1..80).joinToString(" ") { "word" }
        assertTrue(TextReplyFlow.shorten(long).endsWith(", and more"))
    }

    @Test
    fun longSentenceStartingWithNoGoesToTheAssistant() {
        flow.add(alex); flow.announceNext(); say("yes")
        // 2026-10-25 18:06, word for word: this was answered "Okay." and lost.
        val said = "no it's an automated message from a system so we don't need to reply to these also note that it would be nice to use sentence case"
        assertEquals(Step.NotMine, flow.handle(said))
        assertEquals(TextReplyFlow.State.IDLE, flow.state)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun yesWithWordsIsTheDraft() {
        flow.add(alex); flow.announceNext(); say("yes")
        assertEquals("I'll be there in ten.${P}Sending to Alex.", countdown("yeah i'll be there in ten"))
        flow.add(alex.copy(body = "hi")); flow.announceNext(); say("yes")
        assertEquals("What should I say to Alex?", say("yes please"))
    }

    @Test
    fun yesButAndYesAnd() {
        flow.add(alex); flow.announceNext(); say("yes")
        assertEquals("See you at six.${P}Sending to Alex.", countdown("yes and tell him see you at six"))
        // In the countdown, "yes but ..." is a change or a stop, never a send.
        assertEquals("Seven.${P}Sending to Alex.", countdown("yes but make it seven"))
        assertEquals(Step.Cancelled, flow.handle("yes but hold on"))
        assertTrue(sent.isEmpty())
    }

    @Test
    fun askedOtherWaysOnThePhone() {
        // 2026-10-27, word for word.
        flow.add(alex); flow.announceNext(); say("yes")
        assertEquals("thumbs up emoji.${P}Sending to Alex.", countdown("respond to the thumbs up"))
        flow.reset()
        assertTrue(say("can you restate the last text message to me").endsWith("Reply?"))
        flow.reset()
        assertEquals("What should I say to Alex?", say("can you still respond to the last message"))
    }

    @Test
    fun aShortSentenceAtReplyIsTheReply() {
        flow.add(alex); flow.announceNext(); say("yes")
        // 2026-10-27 19:12, word for word: went to the assistant.
        assertEquals("Great thank you.${P}Sending to Alex.", countdown("great thank you"))
        flow.reset(); flow.add(alex.copy(key = "k9")); flow.announceNext(); say("yes")
        assertEquals(Step.NotMine, flow.handle("what time is it in Oslo"))
    }

    @Test
    fun dictationDropsTheLeadIn() {
        flow.add(alex); flow.announceNext(); say("yes"); say("yes")
        // 2026-10-27 15:35: "respond with a thumbs up" was sent as those words.
        assertEquals("thumbs up emoji.${P}Sending to Alex.", countdown("respond with a thumbs up"))
        flow.commit()
        assertEquals(listOf("Alex Morgan" to "👍"), sent)
    }

    @Test
    fun sentenceCaseAndFullStop() {
        assertEquals("I think so and I.e. not yet.", TextReplyFlow.formatDraft("i think so and i.e. not yet"))
        assertEquals("Are you there?", TextReplyFlow.formatDraft("are you there?"))
        assertEquals("Home soon.", TextReplyFlow.formatDraft("home soon."))
    }

    @Test
    fun emojiWholeReplyAndInline() {
        assertEquals("👍", TextReplyFlow.formatDraft("thumbs up"))
        assertEquals("👍", TextReplyFlow.formatDraft("Thumbs-up emoji"))
        assertEquals("💯", TextReplyFlow.formatDraft("100 emoji"))
        // Everyday words stay words unless "emoji" is said.
        assertEquals("Fire.", TextReplyFlow.formatDraft("fire"))
        assertEquals("100.", TextReplyFlow.formatDraft("100"))
        assertEquals("On my way 👍", TextReplyFlow.formatDraft("on my way thumbs up emoji"))
        assertEquals("Love you ❤️ see you soon.", TextReplyFlow.formatDraft("love you heart emoji see you soon"))
        assertEquals("The heart of it is timing.", TextReplyFlow.formatDraft("the heart of it is timing"))
        assertEquals("On my way smiley face emoji.", TextReplyFlow.spoken("On my way 🙂"))
    }

    @Test
    fun replayTheMessage() {
        flow.add(alex); flow.announceNext()
        val r = say("yes")
        // Missed on the phone, 2026-10-26 16:25, word for word: it went to the assistant.
        assertEquals(r, say("can you replay that message again"))
        assertEquals(r, say("what did she say"))
        assertEquals("What should I say to Alex?", say("yes"))
        flow.reset()
        // After the offer lapsed: the last message is read again.
        assertEquals(r, say("repeat the last message"))
        // At "Read it?", "say that again" reads it; it is not a reply saying "again".
        flow.reset(); flow.add(alex.copy(key = "k2")); flow.announceNext()
        assertEquals(r, say("say that again"))
        assertEquals("Ten minutes.${P}Sending to Alex.", countdown("say ten minutes"))
    }

    @Test
    fun replayWithNothingOnOfferGoesToTheAssistant() {
        assertEquals(Step.NotMine, flow.handle("replay the last message"))
        flow.add(alex); flow.announceNext(); flow.reset()
        // Probably about Isaac's own reply: not intercepted.
        assertEquals(Step.NotMine, flow.handle("can you repeat that message"))
    }

    @Test
    fun newestMessageIsOfferedFirst() {
        // 2026-10-28 20:23: a text from family arrived, and the offer named an older Telegram message.
        flow.add(alex.copy(key = "tg", app = "Telegram", sender = "Sam Lee"))
        flow.add(alex.copy(key = "sms", app = "Messages", sender = "Mom"))
        assertEquals("Message from Mom. You have 1 more. Read it?", flow.announceNext())
        flow.reset()
        assertEquals("Message from Sam Lee on Telegram. Read it?", flow.announceNext())
    }

    @Test
    fun blankAnswerIsAskedAgainOnce() {
        flow.add(alex); flow.announceNext()
        assertEquals("Sorry, I didn't catch that. Read it?", flow.repeatQuestion())
        assertEquals(null, flow.repeatQuestion())
        assertEquals("Are you on your way.${P}Reply?", say("yes"))
        assertEquals("Sorry, I didn't catch that. Reply?", flow.repeatQuestion())
    }

    /**
     * A renamed assistant is addressed by its name like "Isaac" was: at "Reply?", "Max, what
     * time is it" goes to the assistant, and "Max read my texts" reads them. The reply body is
     * still the words as said (review 2026-10-29).
     */
    @Test
    fun aRenamedAssistantIsNotTakenAsTheReply() {
        fun cls(s: String) = app.wakelark.settings.AssistantName.forParsing(s, "Max")
        flow.add(alex)
        flow.announceNext()
        flow.handle("yes", cls("yes"))
        assertEquals(TextReplyFlow.State.READ, flow.state)
        assertEquals(Step.NotMine, flow.handle("max what time is it", cls("max what time is it")))
        // Without the name swap it would have been the reply, which is what went wrong.
        flow.add(alex)
        flow.announceNext()
        flow.handle("yes")
        assertTrue(flow.handle("max what time is it") is Step.Countdown)
        flow.reset()

        flow.add(alex)
        assertEquals(Step.NotMine, flow.handle("hey Max, read my texts"))
        assertTrue(flow.handle("hey Max, read my texts", cls("hey Max, read my texts")) is Step.Say)
        assertEquals(TextReplyFlow.State.READ, flow.state)
        // A reply that ends in the name keeps it: the body is never the swapped text.
        assertEquals("Thanks Max.${P}Sending to Alex.", (flow.handle("thanks Max", cls("thanks Max")) as Step.Countdown).text)
    }

    @Test
    fun aMutedChatIsKeptButNeverAnnounced() {
        var muted = false
        val f = TextReplyFlow(isMuted = { muted && it.group == "Tournament chat" }) { _, _ -> true }
        val chat = TextReplyFlow.IncomingText("g1", "WhatsApp", "Dave", "who is up next", "Tournament chat")
        f.add(chat)
        assertEquals(true, f.announceNext()?.contains("Dave in Tournament chat"))
        assertEquals(chat, f.lastConversation())           // "this chat" is the one just announced
        f.reset()
        muted = true
        f.add(TextReplyFlow.IncomingText("g1", "WhatsApp", "Dave", "court three", "Tournament chat"))
        assertEquals(false, f.hasUnread)                    // not offered
        assertEquals(null, f.announceNext())
        f.add(alex)
        assertEquals(true, f.hasUnread)                     // another chat still is
        // A message already waiting when the mute starts is set aside too.
        muted = false
        f.add(TextReplyFlow.IncomingText("g2", "WhatsApp", "Eve", "ok", "Tournament chat"))
        muted = true
        f.setAsideMuted()
        assertEquals(true, f.announceNext()?.contains("Alex Morgan"))
        assertEquals(null, f.announceNext())
    }

    @Test
    fun messageFromBeforeArmingIsKeptButNotAnnounced() {
        flow.add(alex); flow.setAside()
        assertTrue(!flow.hasUnread)
        assertTrue(flow.announceNext() == null)
        assertTrue(say("read my texts").startsWith("Message from Alex Morgan"))
    }
}

package app.wakelark.texts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The privacy line of "When I ask" (2026-10-29): a yes attaches the phone's recent messages
 * to that turn. Every row is a sentence; the failures list says which ones went wrong.
 */
class MessageQuestionTest {
    private val senders = listOf("Sam", "Alex Rivera")

    private val about = listOf(
        "what did Sam say",
        "What did Alex say?",
        "did anyone text me",
        "did anybody message me today",
        "who messaged",
        "who texted me",
        "who was that message from",
        "who sent that text",
        "any new messages",
        "any messages?",
        "anything new texts",
        "do I have any texts",
        "did I get a message from Sam",
        "did I miss a message",
        "have I got any new messages",
        "read my last text",
        "read me the message",
        "read the last message again",
        "what was that message",
        "what did the text say",
        "what did Sam's message say",
        "what's in my messages",
        "what's my last text",
        "did my wife reply",
        "has Sam replied yet",
        "did Alex get back to me",
        "messages from Sam today?",
        "text messages from Alex",
        "hey isaac, any new texts",
        "Isaac did anyone text me",
        "check my messages",
        "tell me if anyone texted",
        "anyone text me?",
        "summarize my unread messages",
    )

    private val notAbout = listOf(
        "text Sam saying I'm on my way",
        "Text Alex that dinner is at six",
        "send a message to Sam",
        "send a new message to Alex saying hi",
        "message Sam that I'm late",
        "reply to Sam",
        "reply to the last message",
        "tell him I'll be there",
        "can you text my wife",
        "I need to text Sam later",
        "please send Alex a text",
        "what's the message of the film",
        "read the text on this label",
        "read this text",
        "what does the text say",
        "copy the text from the page",
        "start a new chat",
        "what did the forecast say",
        "what did the doctor say about my knee",
        "did they write the report",
        "did you text Sam",
        "did I text Sam back",
        "what time is it",
        "set a timer for ten minutes",
        "the message is clear",
        "make the text bigger",
        "",
    )

    @Test
    fun questionsAboutMessages() {
        val wrong = about.filter { !MessageQuestion.isAboutMessages(it, senders) }
        assertEquals("missed: $wrong", emptyList<String>(), wrong)
    }

    @Test
    fun sentencesThatOnlyContainTheWord() {
        val wrong = notAbout.filter { MessageQuestion.isAboutMessages(it, senders) }
        assertEquals("wrongly attached: $wrong", emptyList<String>(), wrong)
    }

    @Test
    fun whatDidXSayNeedsXToHaveWritten() {
        assertEquals(false, MessageQuestion.isAboutMessages("what did Sam say", emptyList()))
        assertEquals(true, MessageQuestion.isAboutMessages("what did Sam say", listOf("Sam")))
        assertEquals(true, MessageQuestion.isAboutMessages("what did Alex say", listOf("Alex Rivera")))
        assertEquals(false, MessageQuestion.isAboutMessages("what did Alexander say", listOf("Alex Rivera")))
    }

    @Test
    fun senderNamedInTheQuestion() {
        assertEquals("Sam", MessageQuestion.senderIn("what did Sam say", senders))
        assertEquals("Alex Rivera", MessageQuestion.senderIn("did Alex reply", senders))
        assertEquals("Alex Rivera", MessageQuestion.senderIn("what was Alex's message", senders))
        assertEquals("Sam", MessageQuestion.senderIn("messages from Sam?", senders))
        assertNull(MessageQuestion.senderIn("any new messages", senders))
        assertNull(MessageQuestion.senderIn("did Samantha text", senders))
    }
}

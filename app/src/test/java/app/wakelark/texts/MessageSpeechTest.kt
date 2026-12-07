package app.wakelark.texts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageSpeechTest {
    private val THUMBS = "👍"
    private val HEART = "❤️"

    @Test
    fun reactionLines() {
        val rows = listOf(
            "Reacted $THUMBS to “see you at six”" to "Alex Morgan reacted with a thumbs up to \"see you at six\".",
            "Reacted with $HEART to: running late" to "Alex Morgan reacted with a heart to \"running late\".",
            "$THUMBS to “on my way”" to "Alex Morgan reacted with a thumbs up to \"on my way\".",
            "Reacted $THUMBS" to "Alex Morgan reacted with a thumbs up.",
            "Alex $THUMBS reacted to “see you at six”" to "Alex Morgan reacted with a thumbs up to \"see you at six\".",
            "Liked “on my way”" to "Alex Morgan reacted with a thumbs up to \"on my way\".",
            "Loved “on my way”" to "Alex Morgan reacted with a heart to \"on my way\".",
            "Laughed at “did you see that”" to "Alex Morgan reacted with a laugh to \"did you see that\".",
            "Emphasized “yes”" to "Alex Morgan reacted with an exclamation mark to \"yes\".",
            // Long quoted text is left out.
            "Reacted $THUMBS to “this is a rather long message that goes on and on and on”" to "Alex Morgan reacted with a thumbs up.",
            // Several emoji.
            "Reacted $THUMBS$HEART to “ok”" to "Alex Morgan reacted with a thumbs up and heart to \"ok\".",
        )
        for ((body, want) in rows) assertEquals(body, want, MessageSpeech.reactionLine("Alex Morgan", body))
    }

    @Test
    fun ordinaryMessagesAreNotReactions() {
        for (body in listOf("Reacting badly to this", "Liked your photo yesterday", "I loved it", "On my way $THUMBS", "$THUMBS", "Reacted", "")) {
            assertNull(body, MessageSpeech.reactionLine("Alex Morgan", body))
        }
    }

    @Test
    fun unknownReactionEmojiFallsThrough() {
        // An emoji not in the table: not announced as a reaction, read as an ordinary text.
        assertNull(MessageSpeech.reactionLine("Alex Morgan", "Reacted 🧿 to “hi”"))
    }

    @Test
    fun emojiBecomeNames() {
        val rows = listOf(
            "On my way $THUMBS" to "On my way thumbs up",
            "$THUMBS" to "thumbs up",
            "Love you $HEART see you" to "Love you heart see you",
            "😂😂" to "face with tears of joy face with tears of joy",
            "Great 👍🏽" to "Great thumbs up",
            "Party 🎉 tonight" to "Party party popper tonight",
            "Hi 🧿 there" to "Hi there",
        )
        for ((body, want) in rows) assertEquals(body, want, MessageSpeech.speakable(body))
    }

    @Test
    fun unknownEmojiOnlySaysAnEmoji() {
        assertEquals("an emoji", MessageSpeech.speakable("🧿"))
    }

    @Test
    fun linksAreALink() {
        assertEquals("Look at a link now", MessageSpeech.speakable("Look at https://example.com/a?b=1 now"))
        assertEquals("a link", MessageSpeech.speakable("www.example.com"))
        assertEquals("Check a link", MessageSpeech.speakable("Check example.com/deals"))
        assertEquals("Meet at 5.30 near the shop.", MessageSpeech.speakable("Meet at 5.30 near the shop."))
    }

    @Test
    fun emailAddressesAndPhoneNumbersAreNamedNotSpelled() {
        val rows = listOf(
            "Mail me at sam.lee@example.com tonight" to "Mail me at an email address tonight",
            "Call 555-0142 or (555) 555-0143 today" to "Call 555-0142 or a phone number today",
            "Call 555-555-0144 now" to "Call a phone number now",
            "Call +1 555 555 0145 now" to "Call a phone number now",
            "Call +15555550146 now" to "Call a phone number now",
            "Order 5555550147 shipped" to "Order 5555550147 shipped",
            "It is 5.30 or 12:45" to "It is 5.30 or 12:45",
            "Dates 2026-10-29 are fine" to "Dates 2026-10-29 are fine",
        )
        for ((body, want) in rows) assertEquals(body, want, MessageSpeech.speakable(body))
    }

    @Test
    fun attachmentsAreNamed() {
        val rows = listOf(
            "Photo" to "a photo", "📷 Photo" to "a photo", "Video" to "a video", "Sent a photo" to "a photo",
            "Voice message (0:05)" to "a voice message", "GIF" to "a GIF", "Sticker" to "a sticker",
            "Photo of the dog is great" to "Photo of the dog is great",
        )
        for ((body, want) in rows) assertEquals(body, want, MessageSpeech.speakable(body))
    }

    @Test
    fun namesAreFullContactNames() {
        val t = TextReplyFlow.IncomingText("k", "Messages", "Alex Morgan", "hi", "Book club")
        assertEquals("Message from Alex Morgan in Book club", TextReplyFlow.who(t))
        assertEquals("Message from Alex Morgan on WhatsApp", TextReplyFlow.who(t.copy(group = null, app = "WhatsApp")))
    }
}

package app.wakelark.texts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReactionShapeTest {

    @Test
    fun tapbackShapeCountsWordsAndKeepsQuoteCodepoints() {
        assertEquals(
            "reaction-shape: liked U+201C <5 words> U+201D | emoji: none | matched=true",
            ReactionShape.logLine("Liked “see you at six tonight”"),
        )
    }

    @Test
    fun emojiReactionLogsCodepoints() {
        assertEquals(
            "reaction-shape: reacted E to U+201C <3 words> U+201D | emoji: U+1F44D | matched=true",
            ReactionShape.logLine("Reacted 👍 to “see you soon”"),
        )
    }

    @Test
    fun variationSelectorsAreListedButDrawnAsOneEmoji() {
        val line = ReactionShape.logLine("Reacted ❤️ to \"ok\"")!!
        assertTrue(line, line.contains("emoji: U+2764 U+FE0F"))
        assertTrue(line, line.startsWith("reaction-shape: reacted E to U+0022 <1 word> U+0022"))
    }

    @Test
    fun unmatchedShapeIsFlagged() {
        val line = ReactionShape.logLine("Reacted with a party to “dinner”")!!
        assertTrue(line, line.endsWith("matched=false"))
    }

    @Test
    fun theWordsThemselvesNeverAppear() {
        val secret = "mortgage password hospital"
        val line = ReactionShape.logLine("Liked “$secret”")!!
        for (w in secret.split(' ')) assertFalse(line, line.contains(w))
        val line2 = ReactionShape.logLine("$secret 😂")!!
        for (w in secret.split(' ')) assertFalse(line2, line2.contains(w))
        assertTrue(line2, line2.contains("<3 words> E"))
    }

    @Test
    fun apostropheInsideAWordIsNotAQuote() {
        val line = ReactionShape.logLine("don't forget 👍")!!
        assertTrue(line, line.startsWith("reaction-shape: <2 words> E"))
        assertFalse(line, line.contains("U+0027"))
    }

    @Test
    fun ordinaryMessagesLogNothing() {
        assertNull(ReactionShape.logLine("Running ten minutes late, start without me"))
        assertNull(ReactionShape.logLine("   "))
    }

    @Test
    fun emojiOnlyMessageIsLogged() {
        assertEquals("reaction-shape: E | emoji: U+1F602 | matched=false", ReactionShape.logLine("😂"))
    }

    @Test
    fun codepointsAreUppercaseHexPaddedToFour() {
        assertEquals(listOf("U+2600"), ReactionShape.emojiCodepoints("sun ☀"))
    }
}

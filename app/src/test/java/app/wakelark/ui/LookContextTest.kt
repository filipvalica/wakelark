package app.wakelark.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Camera mode sends the last chat lines with each frame. Message and call lines (fromTexts)
 * never go: they hold message bodies, reply drafts and contact names (review 2026-10-29).
 */
class LookContextTest {
    @Test
    fun messageAndCallLinesAreLeftOut() {
        val chat = listOf(
            ChatMessage("which of these is cheaper", isUser = true),
            ChatMessage("The left one.", isUser = false),
            ChatMessage("read my texts", isUser = true, fromTexts = true),
            ChatMessage("Message from Sam. The code is 4411. Reply?", isUser = false, fromTexts = true),
            ChatMessage("call Alex", isUser = true, fromTexts = true),
            ChatMessage("Calling Alex.", isUser = false, fromTexts = true),
            ChatMessage("[camera]", isUser = true),
        )
        assertEquals("user: which of these is cheaper\nassistant: The left one.\nuser: [camera]", lookContextOf(chat))
    }

    @Test
    fun sixLinesAtMostAfterTheFilter() {
        val chat = (1..8).map { ChatMessage("line $it", isUser = it % 2 == 1) } + ChatMessage("Sent.", isUser = false, fromTexts = true)
        val out = lookContextOf(chat).split("\n")
        assertEquals(6, out.size)
        assertEquals("user: line 3", out.first())
        assertEquals("assistant: line 8", out.last())
    }
}

package app.wakelark.texts

import app.wakelark.texts.MessageMute.Command
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageMuteTest {
    private val min = 60_000L

    @Test
    fun muteForMinutesAndHours() {
        val cases = mapOf(
            "mute messages for 30 minutes" to 30 * min,
            "Mute my texts for an hour." to 60 * min,
            "mute messages for two hours" to 120 * min,
            "mute messages for 2 hours" to 120 * min,
            "mute text messages for half an hour" to 30 * min,
            "silence my messages for forty five minutes" to 45 * min,
            "mute the messages for a minute" to min,
            "mute messages for 90 mins" to 90 * min,
            "hey isaac mute messages for ten minutes" to 10 * min,
            "mute notifications for 1.5 hours" to 90 * min,
        )
        for ((said, ms) in cases) assertEquals(said, Command.Mute(ms), MessageMute.parse(said))
    }

    @Test
    fun theLongestMuteIsADay() {
        assertEquals(Command.Mute(MessageMute.MAX_MS), MessageMute.parse("mute messages for 100 hours"))
    }

    @Test
    fun unmute() {
        for (said in listOf("unmute messages", "Unmute my texts", "unmute", "turn messages back on", "resume messages")) {
            assertEquals(said, Command.Unmute, MessageMute.parse(said))
        }
    }

    @Test
    fun otherSentencesAreNotMuteCommands() {
        for (said in listOf("mute", "mute the music", "mute messages", "mute messages for a while", "mute messages for 0 minutes", "read my messages",
            "what messages do i have", "mute it", "mute the volume for an hour", "mute sam", "mute this", "mute yourself")) {
            assertNull(said, MessageMute.parse(said))
        }
    }

    @Test
    fun muteOneChat() {
        assertEquals(Command.MuteChat(null, 60 * min), MessageMute.parse("mute this chat for an hour"))
        assertEquals(Command.MuteChat(null, 60 * min), MessageMute.parse("Mute this chat."))
        assertEquals(Command.MuteChat(null, 30 * min), MessageMute.parse("mute this group chat for 30 minutes"))
        assertEquals(Command.MuteChat("tournament", 30 * min), MessageMute.parse("mute tournament for 30 minutes"))
        assertEquals(Command.MuteChat("sam lee", 2 * 60 * min), MessageMute.parse("hey isaac mute sam lee for two hours"))
        assertEquals(Command.MuteChat("tournament", 60 * min), MessageMute.parse("mute the tournament chat"))
        assertEquals(Command.MuteChat("alex", 60 * min), MessageMute.parse("mute messages from alex for an hour"))
        assertEquals(Command.Mute(30 * min), MessageMute.parse("mute messages for 30 minutes"))
    }

    @Test
    fun unmuteAndWhatsMuted() {
        assertEquals(Command.UnmuteChat(null), MessageMute.parse("unmute this chat"))
        assertEquals(Command.UnmuteChat("sam"), MessageMute.parse("unmute sam"))
        assertEquals(Command.UnmuteChat("tournament"), MessageMute.parse("unmute the tournament chat"))
        assertEquals(Command.Unmute, MessageMute.parse("unmute messages"))
        assertNull(MessageMute.parse("unmute the music"))
        assertNull(MessageMute.parse("unmute it"))
        for (said in listOf("what's muted", "what is muted", "which chats are muted", "what chats are muted")) assertEquals(said, Command.WhatsMuted, MessageMute.parse(said))
    }

    private fun msg(sender: String, group: String? = null) = TextReplyFlow.IncomingText("k$sender", "WhatsApp", sender, "hi", group)

    @Test
    fun aMuteMatchesTheConversationByWholeWords() {
        val now = 1_000L
        val list = MessageMute.withChat(emptyList(), "tournament", now + 60 * min, now)
        assertTrue(MessageMute.muted(list, MessageMute.chatName(msg("Dave", "Tournament chat")), now))
        assertFalse(MessageMute.muted(list, MessageMute.chatName(msg("Dave")), now))
        assertFalse(MessageMute.muted(list, MessageMute.chatName(msg("Dave", "Tournaments of old")), now))
        // A one-to-one chat is named by the sender; "Sam" is in "Sam Lee" but "Sa" is nobody.
        val sam = MessageMute.withChat(emptyList(), "Sam", now + min, now)
        assertTrue(MessageMute.muted(sam, "Sam Lee", now))
        assertFalse(MessageMute.muted(MessageMute.withChat(emptyList(), "Sa", now + min, now), "Sam Lee", now))
    }

    @Test
    fun aMuteEndsByItselfAndCanBeLifted() {
        val now = 1_000L
        val list = MessageMute.withChat(emptyList(), "Sam", now + 10 * min, now)
        assertTrue(MessageMute.muted(list, "Sam Lee", now + 10 * min - 1))
        assertFalse(MessageMute.muted(list, "Sam Lee", now + 10 * min))
        assertEquals(emptyList<MessageMute.Chat>(), MessageMute.withoutChat(list, "sam lee"))
        // Muting the same chat again replaces the old end time, and an expired one is dropped.
        val again = MessageMute.withChat(MessageMute.withChat(list, "Joe", now + 10 * min, now), "Sam", now + 99 * min, now + 5 * min)
        assertEquals(listOf(MessageMute.Chat("Joe", now + 10 * min), MessageMute.Chat("Sam", now + 99 * min)), again)
    }

    @Test
    fun mutesSurviveARestartAsAString() {
        val list = listOf(MessageMute.Chat("Tournament chat", 5_000L), MessageMute.Chat("Sam", 9_000L))
        assertEquals(list, MessageMute.decode(MessageMute.encode(list)))
        assertEquals(emptyList<MessageMute.Chat>(), MessageMute.decode(null))
        assertEquals(emptyList<MessageMute.Chat>(), MessageMute.decode("garbage\nx\ty"))
    }

    @Test
    fun theSpokenLines() {
        assertEquals("Muted Tournament chat for 1 hour.", MessageMute.chatMuteReply("Tournament chat", 60 * min))
        assertEquals("Unmuted Sam.", MessageMute.chatUnmuteReply("Sam"))
        assertEquals("Sam was not muted.", MessageMute.chatNotMutedReply("Sam"))
        assertEquals("No chats are muted.", MessageMute.whatsMutedReply(emptyList(), 0L))
        assertEquals("Muted: Sam for 20 minutes more, Tournament chat for 1 hour more.",
            MessageMute.whatsMutedReply(listOf(MessageMute.Chat("Sam", 20 * min), MessageMute.Chat("Tournament chat", 60 * min), MessageMute.Chat("Old", 0L)), 0L))
    }

    @Test
    fun statusLineOnlyWhileItLasts() {
        val fmt = { _: Long -> "3:15 PM" }
        assertEquals("Messages muted until 3:15 PM", MessageMute.statusLine(2_000L, 1_000L, fmt))
        assertNull(MessageMute.statusLine(1_000L, 1_000L, fmt))
        assertNull(MessageMute.statusLine(0L, 1_000L, fmt))
    }

    @Test
    fun spokenDurationsAreShortAndPlural() {
        assertEquals("30 minutes", MessageMute.spoken(30 * min))
        assertEquals("1 minute", MessageMute.spoken(min))
        assertEquals("1 hour", MessageMute.spoken(60 * min))
        assertEquals("2 hours", MessageMute.spoken(120 * min))
        assertEquals("90 minutes", MessageMute.spoken(90 * min))
        assertTrue(MessageMute.muteReply(30 * min, "3:15 PM").contains("3:15 PM"))
    }
}

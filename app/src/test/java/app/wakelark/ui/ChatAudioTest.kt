package app.wakelark.ui

import app.wakelark.commands.ChatAudioCommand

import app.wakelark.service.SentenceSplitter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatAudioTest {
    private val path = "notes/podcasts/weekly-briefing/weekly-briefing-podcast.mp3"

    @Test fun theTagIsFoundAndNeverShownOrSpoken() {
        val reply = "Your 29 minute prep podcast is ready.\n[[audio: $path]]\nSay play the podcast."
        assertEquals(listOf(path), AudioTag.paths(reply))
        assertEquals("Your 29 minute prep podcast is ready.\n\nSay play the podcast.", AudioTag.strip(reply))
        assertEquals("Weekly briefing podcast", AudioTag.title(path))
        assertEquals("29:05", AudioTag.clock(1_745_000))
        assertEquals("1:02:05", AudioTag.clock(3_725_000))
    }

    @Test fun aPathWithDotsAndSpacesStaysInOneSentence() {
        // The tag must reach the strip whole: a sentence cut inside it would be spoken.
        val s = SentenceSplitter()
        val out = s.feed("It is ready. [[audio: Vault/notes v1.2/my prep. podcast.mp3]] Say play the podcast. ") + s.flush()
        val spoken = out.map { AudioTag.strip(it) }.filter { it.isNotBlank() }
        assertFalse(spoken.joinToString(" | "), spoken.any { "audio" in it || ".mp3" in it || "]]" in it })
    }

    @Test fun playNeedsACardAndTheRestNeedALoadedFile() {
        assertEquals(ChatAudioCommand.Play, ChatAudioCommand.parse("play the podcast", hasCard = true, loaded = false))
        assertEquals(ChatAudioCommand.Play, ChatAudioCommand.parse("Hey Isaac, play the audio please", hasCard = true, loaded = false))
        assertNull(ChatAudioCommand.parse("play the podcast", hasCard = false, loaded = false))
        assertNull(ChatAudioCommand.parse("pause", hasCard = true, loaded = false))  // the media command, as before
        assertEquals(ChatAudioCommand.Pause, ChatAudioCommand.parse("pause", hasCard = true, loaded = true))
        assertEquals(ChatAudioCommand.Resume, ChatAudioCommand.parse("resume", hasCard = true, loaded = true))
        assertEquals(ChatAudioCommand.Seek(-30_000), ChatAudioCommand.parse("back 30 seconds", hasCard = true, loaded = true))
        assertEquals(ChatAudioCommand.Seek(-30_000), ChatAudioCommand.parse("go back", hasCard = true, loaded = true))
        assertEquals(ChatAudioCommand.Seek(15_000), ChatAudioCommand.parse("skip ahead fifteen seconds", hasCard = true, loaded = true))
        assertEquals(ChatAudioCommand.Stop, ChatAudioCommand.parse("stop the podcast", hasCard = true, loaded = true))
        assertNull(ChatAudioCommand.parse("play some jazz on Spotify", hasCard = true, loaded = true))
        assertNull(ChatAudioCommand.parse("go back to the chat", hasCard = true, loaded = true))
    }

    @Test fun theChatStripsAudioTagsWhereverItStripsDirectives() {
        val vs = java.io.File("src/main/java/app/wakelark/service/VoiceService.kt").readText()
        assertTrue(vs.contains("AudioTag.strip(sentence.replace(PHONE_DIRECTIVE"))
        assertFalse("every reply shown goes through replyShown", vs.contains("appendAssistantMessage(event.fullText.replace(PHONE_DIRECTIVE"))
        val a = vs.indexOf("ChatAudioCommand.parse(parseText")
        val b = vs.indexOf("var claim = CommandClaim.of(parseText")
        assertTrue("$a < $b", a >= 0 && b >= 0 && a < b)
    }

    @Test fun aRefusedPlayStaysPausedAndSaysWhyOnTheCard() {
        // A tap during a call used to leave the card paused with no word, like a broken button.
        val loaded = ChatAudio.State(path, ChatAudio.Status.PAUSED, 0, 60_000, 100)
        val refused = loaded.focusRefused()
        assertEquals(ChatAudio.Status.PAUSED, refused.status)
        assertEquals("Audio is busy right now.", refused.cardLine("Tap to play", "Downloading"))
        // Playing after all clears it, so the next pause shows the clock again.
        val played = refused.playing()
        assertEquals(ChatAudio.Status.PLAYING, played.status)
        assertNull(played.error)
        assertEquals("0:00 / 1:00", played.copy(status = ChatAudio.Status.PAUSED).cardLine("Tap to play", "Downloading"))
        val src = java.io.File("src/main/java/app/wakelark/ui/ChatAudio.kt").readText()
        assertTrue(src.contains("_state.value = _state.value.focusRefused(); return"))
        assertTrue(java.io.File("src/main/java/app/wakelark/ui/ChatAdapter.kt").readText().contains("s.cardLine("))
    }
}

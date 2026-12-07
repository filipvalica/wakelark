package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec unit O1 — the streaming-speech coordinator.
 *
 * THE BEHAVIOUR CHANGE THIS WHOLE REWRITE IS FOR. VoiceService today receives
 * streaming Chunk events and throws them away, with the comment:
 *     "In VoiceService, we don't speak chunks; we wait for Done to speak the full response."
 * So time-to-first-audio scales with reply LENGTH. CoreDrone's measured waterfall
 * (design-v1.md) instead synthesizes each sentence the moment it completes, so
 * playback of one sentence overlaps synthesis of the next and first-audio latency
 * is independent of how long the reply turns out to be.
 *
 * Implement: class StreamingSpeechCoordinator
 *   fun onChunk(text: String): List<String>   // sentences ready to speak NOW
 *   fun onDone(): List<String>                // trailing remainder, if any
 *   fun reset()
 *
 * It may use SentenceSplitter.
 */
class StreamingSpeechCoordinatorTest {

    @Test fun speaksFirstSentenceBeforeStreamEnds() {
        val c = StreamingSpeechCoordinator()
        val out = c.onChunk("Hello there. And then")
        assertEquals("first sentence must be speakable before Done", listOf("Hello there."), out)
    }

    @Test fun holdsIncompleteSentence() {
        val c = StreamingSpeechCoordinator()
        assertEquals(emptyList<String>(), c.onChunk("This is not finished yet"))
    }

    @Test fun onDoneFlushesTrailingText() {
        val c = StreamingSpeechCoordinator()
        c.onChunk("No terminator")
        assertEquals(listOf("No terminator"), c.onDone())
    }

    @Test fun onDoneIsEmptyWhenEverythingAlreadySpoken() {
        val c = StreamingSpeechCoordinator()
        c.onChunk("All done.")
        assertEquals(emptyList<String>(), c.onDone())
    }

    @Test fun neverSpeaksTheSameSentenceTwice() {
        val c = StreamingSpeechCoordinator()
        val spoken = mutableListOf<String>()
        spoken += c.onChunk("One. Two")
        spoken += c.onChunk(". Three.")
        spoken += c.onDone()
        assertEquals(listOf("One.", "Two.", "Three."), spoken)
    }

    /**
     * The headline property, spec unit T4: first-audio must NOT depend on reply
     * length. Measured as sentence COUNT rather than wall-clock, so the assertion
     * holds on any hardware — CoreDrone's absolute latencies were measured on a
     * Pi 5 CPU and do not transfer to a phone.
     */
    @Test fun firstAudioIndependentOfReplyLength() {
        fun chunksUntilFirstSpeech(reply: String): Int {
            val c = StreamingSpeechCoordinator()
            var n = 0
            for (w in reply.split(" ")) {
                n++
                if (c.onChunk("$w ").isNotEmpty()) return n
            }
            return n
        }
        val short = chunksUntilFirstSpeech("Yes it is.")
        val long = chunksUntilFirstSpeech("Yes it is. " + "Then a lot more follows here. ".repeat(20))
        assertEquals("first speech must occur at the same point regardless of total length",
            short, long)
    }

    @Test fun resetClearsPendingText() {
        val c = StreamingSpeechCoordinator()
        c.onChunk("partial text")
        c.reset()
        assertTrue(c.onDone().isEmpty())
    }

    @Test fun ignoresEmptyChunks() {
        val c = StreamingSpeechCoordinator()
        assertEquals(emptyList<String>(), c.onChunk(""))
        assertEquals(listOf("Hi."), c.onChunk("Hi."))
    }
}

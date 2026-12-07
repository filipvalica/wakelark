package app.wakelark.wakeword

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfWakeGuardTest {
    private val phrase = "Hey Isaac"

    @Test fun aReplyWithWordsTheWakeSpellingFiresOnBlocksToo() {
        // Every look-alike sentence that woke "HEY AS IT" in temp/kws/asit_bench.py (2026-11-17).
        for (t in listOf("Hey, as it turns out we are going to be late.", "As it happens, I was already there.", "Hey, is it raining outside?",
            "Hey, has it arrived yet?", "Okay, as it stands we leave at noon.", "Hey, as if that would work.", "Pay as it comes.",
            "Say the name exactly as it's saved.")) {
            val g = SelfWakeGuard(); g.started(t, phrase, 1_000L)
            assertTrue(t, g.blocks(2_000L))
        }
        for (t in listOf("Is it raining outside?", "It was fine.", "The basis item is ready.")) {
            val g = SelfWakeGuard(); g.started(t, phrase, 1_000L)
            assertFalse(t, g.blocks(2_000L))
        }
    }

    @Test fun aReplyThatSaysThePhraseBlocksADetectionWhileItPlays() {
        val g = SelfWakeGuard()
        g.started("Step 6, say hey Isaac, is keep listening.", phrase, 1_000L)
        assertTrue(g.blocks(2_000L))
        assertTrue(g.blocks(9_000L))
    }

    @Test fun theTailAfterItEndsStillBlocksThenStops() {
        val g = SelfWakeGuard()
        g.started("Don't say hey Isaac.", phrase, 1_000L)
        g.ended(3_000L)
        assertTrue(g.blocks(3_000L + SelfWakeGuard.TAIL_MS))
        assertFalse(g.blocks(3_000L + SelfWakeGuard.TAIL_MS + 1))
    }

    @Test fun aReplyThatDoesNotSayItNeverBlocks() {
        val g = SelfWakeGuard()
        g.started("It is 7 p.m. and Isaac is ready.", phrase, 1_000L)
        assertFalse(g.blocks(1_500L))
        g.started("Hey there.", phrase, 2_000L)
        assertFalse(g.blocks(2_500L))
    }

    @Test fun theNextUtteranceReplacesTheLast() {
        val g = SelfWakeGuard()
        g.started("Say hey Isaac now.", phrase, 1_000L)
        g.ended(2_000L)
        g.started("Okay, done.", phrase, 2_100L)
        assertFalse(g.blocks(2_200L))
    }

    @Test fun aLostEndCallbackDoesNotBlockForever() {
        val g = SelfWakeGuard()
        g.started("say hey isaac", phrase, 1_000L)
        assertTrue(g.blocks(1_000L + SelfWakeGuard.MAX_SPEAKING_MS))
        assertFalse(g.blocks(1_001L + SelfWakeGuard.MAX_SPEAKING_MS))
    }

    @Test fun nothingSpokenYetBlocksNothing() = assertFalse(SelfWakeGuard().blocks(5L))

    @Test fun phraseMatchingIgnoresCaseAndPunctuation() {
        assertTrue(WakePhraseText.contains("Say: Hey, Isaac!", phrase))
        assertTrue(WakePhraseText.contains("HEY ISAAC", phrase))
        assertFalse(WakePhraseText.contains("Heyisaac", phrase))
        assertFalse(WakePhraseText.contains("they isaac", phrase))
        assertFalse(WakePhraseText.contains("anything", ""))
        assertTrue(WakePhraseText.contains("say hey nova please", "Hey Nova"))
    }

    // -- a wake phrase inside a follow-up window is a fresh wake, not a command --

    @Test fun thePhraseAloneOrWithAQuestionIsRecognised() {
        assertEquals("", WakePhraseText.afterPhrase("Hey Isaac", phrase))
        assertEquals("", WakePhraseText.afterPhrase("hey, isaac!", phrase))
        assertEquals("what's up", WakePhraseText.afterPhrase("Hey Isaac what's up", phrase))
    }

    @Test fun aNearMishearingIsRecognisedToo() {
        assertEquals("", WakePhraseText.afterPhrase("hey isaak", phrase))
        assertEquals("", WakePhraseText.afterPhrase("hay isaac", phrase))
        assertEquals("", WakePhraseText.afterPhrase("a isaac", phrase))
        assertEquals("what time is it", WakePhraseText.afterPhrase("hey isaak what time is it", phrase))
    }

    @Test fun ordinarySpeechIsNotTakenForTheWakePhrase() {
        for (t in listOf("cancel", "what time is it", "hey is that right", "hey there how are you", "isaac", "stop", "hi everyone", "hey", "", "the hay is in the barn")) {
            assertNull(t, WakePhraseText.afterPhrase(t, phrase))
        }
    }

    @Test fun anotherPhraseWorksTheSame() {
        assertEquals("", WakePhraseText.afterPhrase("hey nova", "Hey Nova"))
        assertEquals("go on", WakePhraseText.afterPhrase("hey nova go on", "Hey Nova"))
        assertNull(WakePhraseText.afterPhrase("hey isaac", "Hey Nova"))
    }
}

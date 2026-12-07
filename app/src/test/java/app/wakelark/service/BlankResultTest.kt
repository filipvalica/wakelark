package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Test

class BlankResultTest {
    @Test
    fun speechHeardWithNoWordsPlaysTheMissedCueAndReopens() {
        assertEquals(BlankResult.Next.REOPEN_WITH_MISSED_CUE, BlankResult.next(true, true, 5_530L, heardSpeech = true))
    }

    @Test
    fun anEarlyCloseWithNoSpeechReopensSilently() {
        assertEquals(BlankResult.Next.REOPEN_SILENT, BlankResult.next(true, true, 5_530L, heardSpeech = false))
    }

    @Test
    fun aNearlyOverWindowEnds() {
        assertEquals(BlankResult.Next.END, BlankResult.next(true, true, 1_500L, heardSpeech = false))
        assertEquals(BlankResult.Next.END, BlankResult.next(true, true, 400L, heardSpeech = false))
    }

    @Test
    fun speechHeardReopensEvenAtTheEndOfTheWindow() {
        // 2026-11-17 17:59:38: 4.7 s of speech, no words, 850 ms left: the turn was dropped.
        assertEquals(BlankResult.Next.REOPEN_WITH_MISSED_CUE, BlankResult.next(true, true, 850L, heardSpeech = true))
        assertEquals(BlankResult.Next.REOPEN_SILENT, BlankResult.next(true, true, 850L, heardSpeech = true, earlierSpeechMisses = 0))
        // Once per window: noise that fires "speech started" with no words cannot keep it open.
        assertEquals(BlankResult.Next.END, BlankResult.next(true, true, 850L, heardSpeech = true, speechReopenUsed = true))
    }

    @Test
    fun noWindowEnds() {
        assertEquals(BlankResult.Next.END, BlankResult.next(true, false, 5_000L, heardSpeech = true))
        assertEquals(BlankResult.Next.END, BlankResult.next(false, true, 5_000L, heardSpeech = true))
    }

    @Test
    fun theFirstMissWithSpeechReopensSilentlyAndTheNextOneSpeaks() {
        assertEquals(BlankResult.Next.REOPEN_SILENT, BlankResult.next(true, true, 4_743L, heardSpeech = true, earlierSpeechMisses = 0))
        assertEquals(BlankResult.Next.REOPEN_WITH_MISSED_CUE, BlankResult.next(true, true, 4_743L, heardSpeech = true, earlierSpeechMisses = 1))
    }
}

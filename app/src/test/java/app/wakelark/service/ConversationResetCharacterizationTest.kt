package app.wakelark.service

import app.wakelark.service.SourceGuard.fn
import app.wakelark.service.SourceGuard.src
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Characterization of which per-conversation field each reset place clears, before a Conversation object
 * replaces the hand-kept resets (row 392, refactor 2). It reads VoiceService as text: the fields live in an
 * Android-bound class with no JVM harness. A field or timer is "reset" in a function when the function
 * assigns it at the start of a statement, calls reset/clear/cancel/setLength/bump on it, or removes its callback
 * (shown as "-name"). Fields the function only reaches through another function it calls are not listed: see
 * [effectiveAtEnd] for the ones that matter.
 *
 * The table is a snapshot, not a spec of what is right: several gaps in it are real (see [gapsThatTheRefactorMustDecideOn]).
 * When the Conversation object lands, this table is rewritten in the same commit, field by field, so a field
 * that stops being reset shows up as a changed line rather than a silent drop.
 *
 * Not covered: the order of resets, whether a reset runs (branches and early returns), the delayed posts that
 * ConversationGen guards, the fields that are not per-conversation (settings, engines), and what the resets of
 * the ~40 fields are for. About ten places hold a reset and only the six below are listed.
 */
class ConversationResetCharacterizationTest {
    private val vs = src("service/VoiceService.kt")
    private val bargeIn = src("service/BargeIn.kt")
    private val callHold = src("service/CallHold.kt")

    /** The per-conversation fields and timers that matter; anything else a function assigns is not part of the table. */
    private val tracked = setOf(
        "afterSpeaking", "blankSpeechMisses", "callAnnounceActive", "callCountdown", "callFlow.reset", "carryOnOffered",
        "chatAfterSettingShown", "continuationCount", "convGen.bump", "errorStreak.reset", "fillerTickPending", "followUpDeadline",
        "heardWordsThisUtterance", "inContinuation", "inFollowUp", "isVoiceActive", "lateWords", "locationAsk.reset",
        "lookJob", "lookJob.cancel", "lookQueue.clear", "parkingOfferAtMs", "pendingListenCue", "pendingQuestion",
        "pendingUtterance.setLength", "questionMisses", "replyChunkSeen", "replyLogDone", "streamingJob", "streamingJob.cancel",
        "textCountdown", "textFlow.reset", "textHeldByFlow", "timerAnnouncer.clear", "turnInFlight", "typedTurn",
        "wakeToSttTransitionInFlight",
        "-continuationTimeoutRunnable", "-followUpNoSpeechRunnable", "-sttStartRunnable", "-textCountdownRunnable",
    )

    private fun resets(name: String, from: String = vs): Set<String> {
        val out = sortedSetOf<String>()
        for (raw in fn(from, name).lines().drop(1)) {
            val l = raw.trim()
            if (l.startsWith("//") || l.startsWith("*") || l.startsWith("/*")) continue
            Regex("(?:^|;\\s*|\\{\\s*)(?:conv\\.)?(\\w+) = (?!=)").findAll(l).forEach { if (it.groupValues[1] !in setOf("val", "var")) out += it.groupValues[1] }
            Regex("\\b(\\w+)\\.(reset|clear|setLength|bump)\\(").findAll(l).forEach { out += it.groupValues[1] + "." + it.groupValues[2] }
            Regex("\\b(\\w+)\\??\\.cancel\\(\\)").findAll(l).forEach { out += it.groupValues[1] + ".cancel" }
            Regex("removeCallbacks\\((\\w+)\\)").findAll(l).forEach { out += "-" + it.groupValues[1] }
        }
        return out.filter { it in tracked }.toSet()
    }

    private fun set(vararg x: String) = x.toSet()

    @Test fun returnToWakeWordListeningIsTheBigReset() = assertEquals(
        set(
            "-continuationTimeoutRunnable", "-textCountdownRunnable", "afterSpeaking", "blankSpeechMisses", "callAnnounceActive",
            "callCountdown", "callFlow.reset", "carryOnOffered", "chatAfterSettingShown", "continuationCount", "convGen.bump",
            "fillerTickPending", "followUpDeadline", "heardWordsThisUtterance", "inContinuation", "inFollowUp", "isVoiceActive",
            "locationAsk.reset", "lookJob", "lookJob.cancel", "lookQueue.clear", "parkingOfferAtMs", "pendingListenCue",
            "pendingQuestion", "pendingUtterance.setLength", "questionMisses", "replyLogDone", "textCountdown", "textFlow.reset",
            "textHeldByFlow", "timerAnnouncer.clear", "turnInFlight", "typedTurn",
        ),
        resets("returnToWakeWordListening"),
    )

    @Test fun wakeResetsTheTurnCountersAndStartsTheRecognizerWindow() = assertEquals(
        set(
            "-sttStartRunnable", "blankSpeechMisses", "errorStreak.reset", "followUpDeadline", "inFollowUp", "isVoiceActive",
            "pendingListenCue", "questionMisses", "streamingJob", "streamingJob.cancel", "turnInFlight", "typedTurn",
            "wakeToSttTransitionInFlight",
        ),
        resets("onWakeWordDetected"),
    )

    @Test fun endConversationClearsOnlyTheFollowUpWindowAndLateWordsThenCallsTheBigReset() {
        assertEquals(set("-followUpNoSpeechRunnable", "inFollowUp", "lateWords"), resets("endConversation"))
        assertTrue(fn(vs, "endConversation").contains("returnToWakeWordListening("))
    }

    @Test fun endWithErrorToneAddsTheErrorStreak() {
        assertEquals(set("-followUpNoSpeechRunnable", "errorStreak.reset", "inFollowUp"), resets("endWithErrorTone"))
        assertTrue(fn(vs, "endWithErrorTone").contains("dropPendingTurn()"))
        assertTrue(fn(vs, "endWithErrorTone").contains("returnToWakeWordListening("))
    }

    @Test fun wakeWhileThinkingResetsTheUtteranceButKeepsTheErrorStreak() = assertEquals(
        set("blankSpeechMisses", "heardWordsThisUtterance", "pendingUtterance.setLength", "questionMisses", "replyChunkSeen", "turnInFlight"),
        resets("onWakeWhileThinking", bargeIn),
    )

    @Test fun dropPendingTurnDropsTheStreamTimersAndSpeechHook() {
        assertEquals(set("afterSpeaking", "streamingJob", "streamingJob.cancel", "timerAnnouncer.clear"), resets("dropPendingTurn"))
        assertTrue(fn(vs, "dropPendingTurn").contains("dropHeldReply(\"cancelled\")"))
    }

    @Test fun speakSilentlyIsTheTypedTurnEnd() {
        assertEquals(set("afterSpeaking", "turnInFlight"), resets("speakSilently"))
        assertTrue(fn(vs, "speakSilently").contains("returnToWakeWordListening()"))
    }

    @Test fun pauseHeldReplyDropsTheHookAndTheFollowUpWindow() {
        // afterSpeaking was listed here only because fn() ran past pauseHeldReply into the old talk-over timer; the function itself never sets it.
        assertEquals(set("-followUpNoSpeechRunnable", "inFollowUp"), resets("pauseHeldReply"))
    }

    /** The resets a caller gets only by calling another function: abortForCall and cancelWithTone own none. */
    @Test fun effectiveAtEnd() {
        for ((caller, from) in listOf("cancelWithTone" to vs, "abortForCall" to callHold)) {
            assertEquals(caller, emptySet<String>(), resets(caller, from))
            assertTrue(caller, fn(from, caller).contains("returnToWakeWordListening("))
        }
        assertTrue(fn(callHold, "abortForCall").contains("dropPendingTurn()"))
        assertTrue(fn(vs, "cancelByUser").contains("dropPendingTurn()"))
        assertTrue(fn(vs, "cancelByUser").contains("cancelWithTone()"))
    }

    /** Gaps a Conversation object has to settle one way or the other. Each is a fact today, not a verdict. */
    @Test fun gapsThatTheRefactorMustDecideOn() {
        val end = resets("returnToWakeWordListening")
        val wake = resets("onWakeWordDetected")
        // Reset at the end but not at wake: the end always runs first, so a conversation never starts with them dirty,
        // unless the service dies between the two.
        for (f in listOf("afterSpeaking", "heardWordsThisUtterance", "pendingUtterance.setLength", "inContinuation", "continuationCount", "textFlow.reset", "callFlow.reset")) {
            assertTrue(f, f in end && f !in wake)
        }
        // Reset at wake but not at the end: the error streak and the stream job survive between conversations until the next wake.
        assertTrue("errorStreak.reset" in wake && "errorStreak.reset" !in end)
        // Only ever reset in one place.
        assertTrue("lateWords" in resets("endConversation") && "lateWords" !in end)
        assertTrue("replyChunkSeen" in resets("onWakeWhileThinking", bargeIn) && "replyChunkSeen" !in end && "replyChunkSeen" !in wake)
        // endConversation resets lateWords before the big reset, but a conversation that ends by returnToWakeWordListening directly
        // (cancel, call, error, STT fallback) keeps lateWords for the next one.
        assertFalse("lateWords" in resets("endWithErrorTone"))
        // The talk-over fields are not part of any end reset: only clearTalkOverProbation (see TalkOverJudgeCharacterizationTest) and pauseHeldReply touch them.
        val allEnds = end + resets("endConversation") + resets("endWithErrorTone")
        assertTrue(allEnds.none { it.startsWith("talkOver") || it.startsWith("noiseResumedAt") || it == "burst" })
    }

    @Test fun trackedNamesAllExistInTheSource() {
        for (n in tracked) {
            val bare = n.removePrefix("-").substringBefore(".")
            assertTrue(n, Regex("\\b$bare\\b").containsMatchIn(vs))
        }
    }
}

package app.wakelark.service

import app.wakelark.alerts.Alert
import kotlinx.coroutines.Job

/**
 * The state of one conversation: the turn in flight, the follow-up window, held and logged replies, barge-in,
 * the open questions and countdowns, and the cues between turns. The voice service owns one and lends it by
 * reference to the helpers that act on a conversation, so they read and reset the same fields. Which function
 * resets which field is pinned by ConversationResetCharacterizationTest.
 */
class Conversation {
    var isVoiceActive = false

    var streamingJob: Job? = null

    var wakeToSttTransitionInFlight = false

    /** Cue to play when the recognizer reports ready; null once played. */
    var pendingListenCue: String? = null

    /** True while listening for a reply without the wake word, right after the assistant spoke. */
    var inFollowUp = false

    /** True from a wake until the first words after it are handled (a bare "never mind" then is a false wake, not a close). */
    var firstAfterWake = false

    /** elapsedRealtime at which the follow-up window closes; 0 = not started. */
    var followUpDeadline = 0L

    /** The window was extended once after speech with no words (BlankResult.SPEECH_REOPEN_MS). */
    var speechReopenUsed = false

    /** Set at each speech-begin from the recognizer; read by the follow-up deadline (FollowUpExtension). */
    var lastSpeechBeginMs = 0L

    /** The deadline of this follow-up window has already been pushed back once. */
    var followUpExtendedOnce = false

    /** Silent windows for the question now open; reset when anything is said. */
    var questionMisses = 0

    /** Blank results with speech since words were last heard: the first re-listens silently ([BlankResult]). */
    var blankSpeechMisses = 0

    /** Runs instead of the follow-up listen when the current speech ends; set per utterance. */
    @Volatile var afterSpeaking: (() -> Unit)? = null

    var carryOnOffered = false

    // A call ended with a reply held while another conversation was on: the carry-on question is asked when that one ends.
    var carryOnAfterConversation = false

    /**
     * The last reply asked the user something and the mic waits for the answer. A timer, alert or text waits too
     * (owner's rule 2026-11-30: a question and its answer stay together; announcements come when the thread closes).
     */
    var replyAsked = false

    /** A text reply ("Sending to Alex.") or a call ("Calling Natalie.") is in its countdown. */
    var textCountdown = false

    var callCountdown = false

    /** When the open countdown ends; 0 until the mic first opens for it. */
    var countdownDeadline = 0L

    /** True from sending a turn until its reply has finished speaking (or failed). Written on the TTS thread too. */
    @Volatile var turnInFlight = false

    /** The reply was paused with "pause": only "resume" continues it (HeldReplyRules). */
    var pausedByUser = false

    /** The look in flight, so a cancel or a closed camera can end it. */
    var lookJob: Job? = null

    /** A waiting text or finished timer was held back because a question was open; said when the conversation ends. */
    var textHeldByFlow = false

    var speakIdleSince = 0L

    /** A voice-button press that came before the engines were loaded; run once the wake engine exists. */
    var pendingVoiceButton = false

    /** The turn running was typed on the screen: no follow-up mic opens after it. Cleared when speech or the voice button takes over. */
    var typedTurn = false

    /** Typed while a turn was running (or before the engines loaded); sent when that turn ends. */
    var typedQueue: String? = null

    /** A turn the server could not be reached for: sent when the health check next sees it (OfflineTurn). */
    var heldTurn: OfflineTurn.Held? = null

    /** Set while a held turn is being sent, so the send keeps its turn id and does not add the words to the chat again. */
    var resendHeld: OfflineTurn.Held? = null

    /** A held turn expired and the next server turn has not said so yet. */
    var expiredUnsaid = false

    /**
     * Real words have arrived in the current utterance (a non-blank partial), so the user is
     * mid-sentence. Without this check a text that arrives while the user is talking takes
     * the mic for its announcement, and what they said is dropped. Partials never touch
     * pendingUtterance, so that check alone could not see it.
     */
    var heardWordsThisUtterance = false

    /** Pieces of one spoken turn, joined across Google's premature end-of-speech. */
    val pendingUtterance = StringBuilder()

    /** Part of [pendingUtterance] is a promoted partial (a blank final replaced by the last half-heard guess); see ReplySeek.mayRun. */
    var utterancePromoted = false

    var inContinuation = false

    var continuationCount = 0

    /** Words said after the last turn was sent (TalkOverConfirm.keepAfterSend); the follow-up sends them instead of listening. */
    var lateWords: String? = null

    /** Set when a continuation window is closed by us; the stop may still deliver a stray result. */
    var discardNextResult = false

    /** Set by VoiceService.runPhoneDirective for the one flush it triggers. */
    var directiveFlush = false

    /**
     * The turn now with the assistant was started by its own [[do: ...]]. Directives in that
     * reply are dropped: a reply to [[do: take a look at this]] that asked for another look
     * would shoot and send again, round after round, with nobody talking.
     */
    var turnFromDirective = false

    /** The wake listener is running during the assistant's speech so "hey isaac" can cut in. */
    var bargeInArmed = false

    /** The listener was armed for the wait on the server (BRG-1), not for speech: wake phrase only, no talk-over. */
    var bargeInForThinking = false

    /** The rest of a reply that was talked over: sentences not yet spoken, in order. */
    val heldReply = mutableListOf<String>()

    /** While true, the still-running reply stream adds its sentences to [heldReply] instead of speaking them. */
    var replyHeld = false

    var heldStreamDone = false

    var heldAt = 0L

    /**
     * Every sentence of the current streamed reply, spoken or not, in order: what "go back"
     * and "skip ahead" move through. While a reply is held,
     * [heldReply] is always its tail, so the sentence it stopped on is replyLog.size - heldReply.size.
     * Link-only sentences are left out of both, as the voice skips them.
     */
    val replyLog = mutableListOf<String>()

    /** The reply was said to the end and its follow-up window is still open: "go back" replays from the log. */
    var replyLogDone = false

    /** How far into the held sentence the voice was when it stopped. */
    var heldIntoMs = 0L

    /** Set by "where did I park?": a yes in the next turn starts walking directions to the car. */
    var parkingOfferAtMs = 0L

    /** A setting was just changed on screen: the next thing the user says returns to the chat (runSetSetting). */
    var chatAfterSettingShown = false

    /** The one question just read aloud: the next words may answer it by voice (Alerts.answerIndex), then it is cleared. */
    var pendingQuestion: app.wakelark.alerts.Alert? = null

    /** The line being said is an announcement that waits for an answer ("Timer done", a server question): it keeps the mic with Keep listening off. */
    var announcementAsks = false

    var replyChunkSeen = false

    /** elapsedRealtime at which the "heard you" tone just played ends; the tick waits for it. */
    var thinkingCueEndsAt = 0L

    /** "Still working on it." has been queued for this turn. */
    var fillerSaid = false

    /** The tick was stopped by that line and comes back once it has been said. */
    var fillerTickPending = false

    /** The app mid-conversation is announcing a ringing call, the one time a call mode is expected. */
    var callAnnounceActive = false
}

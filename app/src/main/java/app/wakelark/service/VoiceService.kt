package app.wakelark.service

import app.wakelark.audio.AudioFocusPolicy
import app.wakelark.audio.CallInterrupt
import app.wakelark.audio.CueTiming
import app.wakelark.button.VoiceButtonAction
import app.wakelark.texts.QuestionReprompt
import app.wakelark.timers.AnnounceGate

import android.app.*
import app.wakelark.settings.SettingVoice
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.Binder
import android.os.Build
import android.os.SystemClock
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import app.wakelark.audio.CallState
import app.wakelark.audio.ConversationAudio
import app.wakelark.texts.MessageListener
import app.wakelark.texts.TextReplyFlow
import app.wakelark.texts.InboxUploader
import app.wakelark.commands.CommandClaim
import app.wakelark.commands.PhoneCommand
import app.wakelark.calls.CallFlow
import app.wakelark.calls.Dialer
import app.wakelark.camera.CameraMode
import app.wakelark.camera.CameraModeCommand
import app.wakelark.texts.AnnounceStop
import app.wakelark.texts.MessageMute
import app.wakelark.camera.PhotoCommand
import app.wakelark.media.MediaCommand
import app.wakelark.timers.StopwatchCommand
import app.wakelark.timers.StopwatchManager
import app.wakelark.timers.TimerCommand
import app.wakelark.timers.TimerManager
import app.wakelark.timers.TimerVoice
import app.wakelark.timers.TimerAnnouncer
import app.wakelark.timers.TimerRinging
import app.wakelark.media.MediaControl
import app.wakelark.navigation.ActivityStarter
import app.wakelark.navigation.NavigationCommand
import app.wakelark.audio.SpokenCues
import app.wakelark.stt.UtteranceHeuristics
import app.wakelark.diag.AudioDiagnostics
import app.wakelark.diag.DiagUploader
import app.wakelark.util.AppLogger
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.wakelark.R
import app.wakelark.api.ApiErrorKind
import app.wakelark.api.ConnectionMonitor
import app.wakelark.api.AssistantApiClient
import app.wakelark.api.RetryPolicy
import app.wakelark.api.WarmCall
import app.wakelark.audio.VoipDetector
import app.wakelark.audio.HeadphoneDetector
import app.wakelark.audio.AudioRouteProbe
import app.wakelark.audio.WakeFilterPolicy
import app.wakelark.settings.AssistantName
import app.wakelark.settings.Patience
import app.wakelark.settings.SettingsManager
import app.wakelark.stt.AndroidSttEngine
import app.wakelark.stt.SttErrorLine
import app.wakelark.stt.WordFixes
import app.wakelark.tts.AndroidTtsEngine
import app.wakelark.ui.MainActivity
import app.wakelark.ui.VoiceSessionState
import app.wakelark.ui.ChatHistoryManager
import app.wakelark.wakeword.SpeechRecognizerWakeEngine
import app.wakelark.wakeword.KwsWakeWordEngine
import app.wakelark.wakeword.WakeListenerSetup
import app.wakelark.wakeword.WakeWordEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import java.util.*

/**
 * Foreground Service — keeps voice pipeline alive when screen is off.
 *
 * Flow:
 *   KwsWakeWordEngine (or SpeechRecognizerWakeEngine) → AndroidSttEngine → on-phone commands or AssistantApiClient (SSE) → AndroidTtsEngine → follow-up listen or back to the wake word
 */
class VoiceService : LifecycleService() {
    companion object {
        const val ALARMS_NOT_SHARED = "Alarms and timers aren't shared with the assistant. You can turn that on in Settings, Privacy."
        /** Silence this long after "Read it?" or "Reply?" counts as no. */
        private const val TEXT_ANSWER_WINDOW_MS = 8_000L
        private val AFFIRM_PREFIX = Regex("^(?:yes|yeah|yep|okay|ok|sure|please)[,.!]?\\s+", RegexOption.IGNORE_CASE)
        /** "[[do: start the stopwatch]]" at the end of the assistant's reply: a command for the phone to run. */
        private val PHONE_DIRECTIVE = Regex("\\[\\[\\s*do:\\s*([^\\]]+?)\\s*\\]\\]", RegexOption.IGNORE_CASE)
        private const val TAG = "VoiceService"
        /** After a reply's first [[do: ...]], how long the rest of the reply may take to bring more. */
        private const val DIRECTIVE_COLLECT_MS = 700L
        /** Extra listening after a result that looks unfinished (UtteranceHeuristics). */
        private const val CONTINUATION_WINDOW_MS = 2500L
        private const val READY_WATCHDOG_MS = 3000L
        /** Headset link release to media command: long enough for the player to get the earbuds back. */
        private const val MEDIA_AFTER_RELEASE_MS = 800L
        /** The cancel listener of a held turn checks every 1.5 s that the mic is still open, at most 14 times (about 20 s, the fix budget). */
        private const val WORK_LISTEN_REARM_MS = 1_500L
        private const val WORK_LISTEN_MAX_REARMS = 14
        /** Optional send-now phrase ("over over") at the very end of an utterance: send at once, no continuation wait. */
        private val SEND_NOW = Regex("[,.\\s]*\\bover[,.\\s]+over[.!]?\\s*$", RegexOption.IGNORE_CASE)

        const val ACTION_START = "app.wakelark.START"
        const val ACTION_STOP = "app.wakelark.STOP"
        const val ACTION_PAUSE_MANUAL_MIC = "app.wakelark.PAUSE_MANUAL_MIC"
        const val ACTION_RESUME_MANUAL_MIC = "app.wakelark.RESUME_MANUAL_MIC"
        const val ACTION_VOICE_MODE_CHANGED = "app.wakelark.VOICE_MODE_CHANGED"
        const val ACTION_REFRESH_SETTINGS = "app.wakelark.REFRESH_SETTINGS"
        const val ACTION_REARM_WAKE_WORD = "app.wakelark.REARM_WAKE_WORD"
        const val EXTRA_VOICE_MODE_ENABLED = "voice_mode_enabled"
        const val ACTION_VOICE_BUTTON = "app.wakelark.VOICE_BUTTON"
        const val EXTRA_BUTTON_SOURCE = "button_source"
        const val ACTION_CALIBRATE_WAKE = "app.wakelark.CALIBRATE_WAKE"
        const val ACTION_TYPED_TURN = "app.wakelark.TYPED_TURN"
        /** Test mode `directive`: run EXTRA_TYPED_TEXT as if a reply carried [[do: ...]] (the test rig). */
        const val ACTION_TEST_DIRECTIVE = "app.wakelark.TEST_DIRECTIVE"
        /** Test mode `private-on`: say EXTRA_TYPED_TEXT aloud, outside the chat. */
        const val ACTION_TEST_SAY = "app.wakelark.TEST_SAY"
        const val EXTRA_TYPED_TEXT = "typed_text"
    }


    // ===== State and the follow-up window =====

    /** The per-conversation state, shared by reference with the helpers (service/Conversation.kt). */
    private val conv = Conversation()

    /** The guided wake calibration (service/WakeCalibrationRun): this class only lends it speech, cues and a timer. */
    private val wakeCalibration by lazy {
        WakeCalibrationRun(object : WakeCalibrationRun.Host {
            override fun engine() = if (::wakeWordEngine.isInitialized) wakeWordEngine as? KwsWakeWordEngine else null
            override fun phrase() = settingsManager.getWakePhrase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            override fun now() = System.currentTimeMillis()
            override fun say(line: String, then: () -> Unit) {
                conv.afterSpeaking = { endConversation(); then() }
                sayLocal(line)
            }
            override fun cue(heard: Boolean) { cuePlayer.play(if (heard) R.raw.ack_chirp_02 else R.raw.ack_chirp_01, 1.0f, "tone(calibration ${if (heard) "heard" else "speak"})") }
            override fun saveProfiles(text: String) = settingsManager.setWakeProfiles(text)
            override fun saveDevices() = app.wakelark.settings.DeviceStore.save(settingsManager)
            override fun connectedDevice() = KwsWakeWordEngine.devices.primary(app.wakelark.audio.ConnectedDevices.read(this@VoiceService))
            override fun postDelayed(delayMs: Long, r: Runnable) { cueHandler.postDelayed(r, delayMs) }
            override fun cancelPost(r: Runnable) { cueHandler.removeCallbacks(r) }
        })
    }

    /** "Calibrate the wake word" by voice or from Settings: speaks the steps; the measuring starts when the idle listener comes up. */
    private fun runWakeCalibration(text: String?) {
        if (text != null) chatHistoryManager.appendUserMessage(text)
        beginResult("wake-calibration")
        wakeCalibration.start()
    }

    private lateinit var wakeWordEngine: WakeWordEngine
    private lateinit var sttEngine: AndroidSttEngine
    private lateinit var ttsEngine: AndroidTtsEngine
    private lateinit var assistantApi: AssistantApiClient
    private lateinit var settingsManager: SettingsManager
    private lateinit var connectionMonitor: ConnectionMonitor
    private lateinit var headphoneDetector: HeadphoneDetector
    private lateinit var chatHistoryManager: ChatHistoryManager

    private var powerConnectionReceiver: BroadcastReceiver? = null
    private var powerReceiverRegistered = false

    /** The mic wake lock and the charging screen hold. */
    private val powerHolds by lazy { PowerHolds(this, cueHandler, { settingsManager }, { voiceModeEnabled }) }
    /** Asks for a missing permission when a voice command needs it. */
    private val permissions by lazy { app.wakelark.setup.PermissionAsk(this) }
    /** Location refusals, no-fix lines and the "nearest X" routing. */
    private val location by lazy { app.wakelark.location.LocationVoice(this, { settingsManager }, permissions) { foreground.hasLocation } }
    // Track last wake word settings to skip unnecessary engine recreation on settings saves
    private var lastWakeSetup: WakeListenerSetup? = null

    /**
     * The spoken cue and the wake phrase caught at the start of a turn, for the current
     * assistant name ([AssistantName.leadingEcho]): "hey Isaac" said twice while a follow-up
     * was open was sent as the question. Rebuilt only on a rename.
     */
    private var echoFor = ""
    private var echoRegex = AssistantName.leadingEcho(AssistantName.DEFAULT)
    private fun leadingCueEcho(): Regex {
        val name = AssistantName.current
        if (name != echoFor) { echoRegex = AssistantName.leadingEcho(name); echoFor = name }
        return echoRegex
    }

    /** Text for the on-phone command parsers, with the assistant's name as the "isaac" they know. */
    private fun forParsing(text: String) = AssistantName.forParsing(text, AssistantName.current)
    // Must be loaded from settings in onCreate() before any engine or wake-word start uses it.
    // Class-level default is false so boot-start doesn't accidentally start before settings are read.
    private var voiceModeEnabled = false
    private val cueHandler = Handler(Looper.getMainLooper())
    // A change to a setting the service reads (SettingsManager.SERVICE_KEYS) re-reads them after a short pause, so a slider drag is one refresh.
    // SharedPreferences holds its listeners weakly: this field keeps it alive.
    private val settingsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in SettingsManager.SERVICE_KEYS) { changedKeys.add(key ?: return@OnSharedPreferenceChangeListener); cueHandler.removeCallbacks(settingsRefresh); cueHandler.postDelayed(settingsRefresh, 400L) }
    }
    private val changedKeys = linkedSetOf<String>()  // main thread only; named in the log line the test rig reads
    private val settingsRefresh = Runnable {
        AppLogger.i(TAG, "Settings applied: ${changedKeys.joinToString()}")
        changedKeys.clear()
        refreshFromSettings()
    }
    private val overrideHandler = Handler(Looper.getMainLooper())
    private var sttFallbackTimeoutRunnable: Runnable? = null
    private var manualMicOverride = false
    private val foreground by lazy { ServiceForeground(this, cueHandler, { voiceModeEnabled }, { connectionMonitor.state.value }) }
    private var enginesStarted = false

    /** When the next periodic diag line is due: how late it runs is the main thread's lag. */
    private var periodicDiagDueAt = 0L
    /** With diagnostics upload on, the log also ships every 20 s so state between turns is visible. */
    private val periodicDiagUpload: Runnable = object : Runnable {
        override fun run() {
            val mainLagMs = if (periodicDiagDueAt == 0L) 0L else (SystemClock.elapsedRealtime() - periodicDiagDueAt).coerceAtLeast(0L)
            app.wakelark.diag.WakeClips.baseUrl = settingsManager.getServerUrl()
            app.wakelark.diag.WakeClips.token = settingsManager.getApiToken()
            DiagUploader.token = settingsManager.getApiToken()
            DiagUploader.upload(settingsManager.getServerUrl(), "periodic state=${VoiceSessionState.state.value} voiceMode=$voiceModeEnabled active=${conv.isVoiceActive} followUp=${conv.inFollowUp} cont=${conv.inContinuation} " +
                // Heap, native heap and threads every 20 s, so a slow climb toward running out of heap shows in the log.
                Runtime.getRuntime().let { r -> "heap=${(r.totalMemory() - r.freeMemory()) shr 20}/${r.maxMemory() shr 20}MB native=${android.os.Debug.getNativeHeapAllocatedSize() shr 20}MB threads=${Thread.activeCount()} mainLagMs=$mainLagMs" })
            periodicDiagDueAt = SystemClock.elapsedRealtime() + 20_000L
            cueHandler.postDelayed(this, 20_000L)
        }
    }


    /** Follow-up window = the Settings "Silence Timeout" slider, so the user can tune it without a build. */
    private fun followUpWindowMs(): Long {
        val ms = KeepListening.windowMs(settingsManager.isKeepListening(), settingsManager.getKeepListeningSeconds(),
            settingsManager.getSilenceTimeout().coerceIn(5, 60) * 1000L)
        // "Read it?" / "Reply?": silence means no, and waiting the full window for it is slow.
        return if (textFlow.awaitingAnswer || callFlow.awaitingAnswer) minOf(ms, TEXT_ANSWER_WINDOW_MS) else ms
    }

    /** The follow-up window runs [ms] more from now (FollowUpExtension, BlankResult.SPEECH_REOPEN_MS). */
    private fun extendFollowUp(ms: Long) {
        conv.followUpDeadline = SystemClock.elapsedRealtime() + ms
        cueHandler.removeCallbacks(followUpNoSpeechRunnable)
        cueHandler.postDelayed(followUpNoSpeechRunnable, ms)
    }

    /** Follow-up window: no speech within this long after the cue = conversation over. */
    private val followUpNoSpeechRunnable: Runnable = object : Runnable { override fun run() {
        if (HeldReplyRules.mayAutoResume(hasHeldReply, conv.pausedByUser)) { AppLogger.i(TAG, "Follow-up: nothing said after the interruption"); held.resumeHeldReply(); return }
        // The window can end just after the user begins to speak. Speech that has just
        // begun, or words already coming in, get one more short wait (FollowUpExtension).
        val now = SystemClock.elapsedRealtime()
        val more = FollowUpExtension.extendMs(now, conv.lastSpeechBeginMs, conv.heardWordsThisUtterance, conv.followUpExtendedOnce)
        if (more > 0L) {
            conv.followUpExtendedOnce = true
            AppLogger.i(TAG, "Follow-up: speech began just before the deadline — waiting ${more}ms more")
            extendFollowUp(more)
            return
        }
        AppLogger.i(TAG, "Follow-up window ${followUpWindowMs()}ms elapsed with no speech — back to wake word")
        if ((textFlow.awaitingAnswer || callFlow.reasksOnSilence) && repromptSilentQuestion()) return
        if (textFlow.silence() == TextReplyFlow.Step.Cancelled || callFlow.silence() == CallFlow.Step.Cancelled) {
            AppLogger.i(TAG, "Texts/calls: no answer -> cancelled")
            chatHistoryManager.appendAssistantMessage("Cancelled.", fromTexts = true)
            cancelWithTone()
        } else endConversation()
    } }


    /**
     * A question of the text flow ("Read it?", "Reply?") got no answer in its window. First miss:
     * the question again, shorter and with no apology (END-4). Second: the two answers that work
     * (END-5). Third: give up with the error tone and drop the pending reply (END-6). True when
     * this handled the window.
     */
    private fun repromptSilentQuestion(): Boolean {
        val misses = conv.questionMisses
        val limit = errorStreak.miss()
        val line = if (limit) null
            else if (callFlow.reasksOnSilence) QuestionReprompt.callLine(callFlow.state, misses, callFlow.choiceNames())
            else QuestionReprompt.line(textFlow.state, misses)
        if (line == null) {
            AppLogger.i(TAG, "Texts: no answer after $misses reprompts — ending with the error tone")
            textFlow.silence()
            callFlow.silence()
            chatHistoryManager.appendAssistantMessage("Cancelled.", fromTexts = true)
            endWithErrorTone("no answer to the question")
            return true
        }
        conv.questionMisses++
        AppLogger.i(TAG, "Texts: no answer at ${textFlow.state} — asking again (miss ${conv.questionMisses})")
        chatHistoryManager.appendAssistantMessage(line, fromTexts = true)
        speakLocal(line)
        return true
    }

    /** Failed turns in a row (END-6). */
    private val errorStreak = ErrorStreak()


    // One result line per phone command (DirectiveResult), why a reply is held from outside (Interruptions),
    // and the call question "Want me to carry on?" while it waits for its answer.
    private val directiveLog = DirectiveResult(onResult = { kind, ok, _ ->
        if (app.wakelark.state.ActionLog.finish(kind, ok)) app.wakelark.state.PhoneStateSync.actionsChanged()
    }) { AppLogger.i(DirectiveResult.TAG, it) }
    private val interruptions = Interruptions()
    /** Reply sentences the TTS layer refused while a call was live; merged into the held reply. */
    private val blockedByCall = java.util.Collections.synchronizedList(mutableListOf<String>())


    /** The countdown ran out: send, unless the user is mid-sentence (then their words decide). */
    private val textCountdownRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!conv.textCountdown && !conv.callCountdown) return
            if (conv.heardWordsThisUtterance || conv.inContinuation) {
                AppLogger.d(TAG, "Texts: countdown over while speaking — waiting for the words")
                return
            }
            cueHandler.removeCallbacks(followUpNoSpeechRunnable)
            stopSttQuietly()
            if (conv.callCountdown) {
                conv.callCountdown = false
                when (val done = callFlow.commit()) {
                    is CallFlow.Step.Dial -> callVoice.dialNow(done)
                    is CallFlow.Step.SendText -> callVoice.sendNewText(done)
                    else -> Unit
                }
                return
            }
            conv.textCountdown = false
            val step = textFlow.commit()
            AppLogger.i(TAG, "Texts: countdown over -> ${textFlow.state}")
            if (step is TextReplyFlow.Step.Say) {
                chatHistoryManager.appendAssistantMessage(step.text, fromTexts = true)
                conv.turnInFlight = true
                // "Sent." ends it: reopening the mic after it read as one more question.
                conv.afterSpeaking = { endConversation() }
                speakLocal(step.text)
            }
        }
    }


    /** Moves every time a conversation ends; delayed posts captured before it are stale (ConversationGen). */
    private val convGen = ConversationGen()
    /** Keeps the idle wake listener alive after it dies (WakeRearm). */
    private val wakeRearm = WakeRearm()
    private val wakeRearmRunnable = Runnable {
        if (voiceModeEnabled && !conv.isVoiceActive && !manualMicOverride && !CallState.inCall(this)) {
            AppLogger.i(TAG, "Wake listener: re-arming after a failure")
            startWakeWordListening()
        }
    }
    private val heldExpiryRunnable = Runnable { expireHeldTurn() }
    private fun midFlow() = MidFlow.active(callFlow.state != CallFlow.State.IDLE, textFlow.awaitingAnswer, conv.callCountdown, conv.textCountdown)


    // ===== Utterance intake =====

    private var continuationWindowMs = CONTINUATION_WINDOW_MS

    private val continuationTimeoutRunnable = Runnable {
        AppLogger.i(TAG, "Continuation: no more speech in ${continuationWindowMs}ms — sending")
        conv.discardNextResult = true
        stopSttQuietly()
        flushUtterance()
    }

    /**
     * Every STT result lands here. Google ends an utterance on a ~2 s thinking pause and
     * ignores our silence settings, so a result that looks unfinished (UtteranceHeuristics)
     * reopens the mic for CONTINUATION_WINDOW_MS, without a cue, and the pieces are joined.
     * A complete-looking result is sent at once, so normal turns pay no extra latency.
     */
    private fun onUtterance(raw: String) {
        if (cancelUnprompted()) { returnToWakeWordListening(); return }  // the user spoke before the watch remark began
        if (conv.turnInFlight && workWaiting) { onUtteranceDuringWork(raw); return }
        if (conv.turnInFlight && talkOverJudge.keepLateWords(raw)) {
            talkOver.keepLateTalkOver(raw); return
        }
        if (conv.turnInFlight && TalkOverConfirm.keepAfterSend(raw, conv.replyChunkSeen, conv.streamingJob?.isActive == true)) {
            conv.lateWords = listOfNotNull(conv.lateWords, raw.trim()).joinToString(" ")
            AppLogger.i(TAG, "Words after the send kept for the next turn: '$raw'")
            return
        }
        if (conv.turnInFlight) {
            // The recognizer can send a stray blank result 2 ms after the
            // real one; read as "said nothing", it ended the conversation and
            // released the Buds while the assistant's reply was still coming. Nothing the recognizer
            // says between sending a turn and the reply finishing is a new utterance.
            AppLogger.d(TAG, "Ignoring STT result while a turn is in flight: '$raw'")
            return
        }
        if (!conv.isVoiceActive) {
            // Stopping the mic at the end of a conversation delivers a late result; ignore it,
            // or "Didn't catch that." plays on top of "Stopped listening."
            AppLogger.d(TAG, "Ignoring STT result after the conversation ended: '$raw'")
            return
        }
        if (conv.discardNextResult) {
            conv.discardNextResult = false
            AppLogger.d(TAG, "Continuation: discarding stray result after window close: '$raw'")
            return
        }
        conv.typedTurn = false
        cueHandler.removeCallbacks(continuationTimeoutRunnable)
        val piece = raw.trim()
        if (piece.isNotEmpty()) {
            if (conv.pendingUtterance.isNotEmpty()) conv.pendingUtterance.append(' ')
            conv.pendingUtterance.append(piece)
            // Camera mode picks the sharpest frame from just before this moment.
            look.lastSpeechEndMs = SystemClock.elapsedRealtime()
            if (sttEngine.lastResultPromoted) conv.utterancePromoted = true
        }
        val text = conv.pendingUtterance.toString()
        val wasContinuation = conv.inContinuation
        conv.inContinuation = false
        if (SEND_NOW.containsMatchIn(text)) {
            // Walkie-talkie "over over": send now, skip the continuation wait.
            val stripped = text.replace(SEND_NOW, "").trim()
            conv.pendingUtterance.setLength(0)
            conv.pendingUtterance.append(stripped)
            AppLogger.i(TAG, "Send-now phrase heard — sending immediately")
            flushUtterance()
            return
        }
        // "Pause" and "lap" are whole commands; waiting to see if a sentence follows held it 10 s
        // before it ran. "Cancel" still waits: it is often the
        // start of "cancel the pasta timer".
        val parsed = forParsing(text)
        // A command switched off in Settings waits like any sentence: it is going to the assistant.
        val on = commandSwitches()
        val media = if (on(PhoneCommand.MEDIA)) MediaCommand.parse(parsed) else null
        if ((media != null && media != MediaCommand.STOP_LISTENING) || (on(PhoneCommand.STOPWATCH) && StopwatchCommand.parse(parsed) != null) ||
            (on(PhoneCommand.PHOTO) && PhotoCommand.isCompleteAsSaid(parsed)) ||
            (on(PhoneCommand.SCREENSHOT) && app.wakelark.screenshot.ScreenshotCommand.isCompleteAsSaid(parsed)) ||
            // "What's muted" and the other mute commands are whole as said. Waiting 2.5 s reopened the recognizer, and the
            // reply was then spoken over its live capture, and the line was not heard in the room.
            MessageMute.parse(parsed) != null ||
            look.cameraModeCommand(parsed)?.let { it == CameraModeCommand.LEAVE || on(PhoneCommand.CAMERA_MODE) } == true ||
            (on(PhoneCommand.REPLY_CONTROLS) && ReplySeek.claimsFor(parsed, hasHeldReply, held.replyFinishedInFollowUp()) != null)) {
            flushUtterance()
            return
        }
        // A short answer to "Read it?", "Reply?", "Answer?", "which one?" or inside a 3 s
        // countdown ("yes", "no", "cancel") is complete as said; waiting 2.5 s for more ate
        // most of the countdown. Dictation is left to the normal wait, and so is "yes but"
        // or "yes and": the rest of the sentence is still coming.
        val flowQuestion = textFlow.state in setOf(TextReplyFlow.State.OFFERED, TextReplyFlow.State.GIST, TextReplyFlow.State.READ, TextReplyFlow.State.SENDING) ||
            callFlow.state != CallFlow.State.IDLE
        if (flowQuestion && text.trim().split(Regex("\\s+")).size <= 3 && !UtteranceHeuristics.endsOnConnector(text)) {
            flushUtterance()
            return
        }
        // After the recognizer already held the mic through a long pause ("answer-pause"), only a
        // sentence left hanging gets the extra window; a long, complete-looking answer is sent.
        val heldLongPause = sttEngine.lastEndpoint == "answer-pause"
        val shortPhraseWords = Patience.effective(settingsManager.getPatience()).shortPhraseWords
        // A partial promoted early (no final after Google's end of speech) was sent as-is before, losing the rest of the
        // sentence ("...on my last"). It listens on for what is left of the pause, so a finished sentence goes at about
        // the same time as before.
        val earlyLeftMs = sttEngine.earlyPromoteRemainingMs
        val waitMs = when {
            text.isBlank() -> 0L
            earlyLeftMs > 0 && !UtteranceHeuristics.looksUnfinished(text, shortPhraseWords) -> earlyLeftMs
            heldLongPause && !UtteranceHeuristics.looksUnfinished(text, shortPhraseWords) -> 0L
            else -> UtteranceHeuristics.continuationWaitMs(text, settingsManager.getSendWaitMs(), shortPhraseWords)
        }.let { base ->
            // Just after a route change a finished-looking result still waits about 1 s: speech that resumes joins this utterance.
            app.wakelark.audio.RouteSettle.joinWaitMs(base, text.isBlank(), SystemClock.elapsedRealtime())
        }
        if (waitMs > 0 && !(wasContinuation && piece.isEmpty()) && conv.continuationCount < UtteranceHeuristics.maxContinuations(text)) {
            conv.continuationCount++
            continuationWindowMs = waitMs
            AppLogger.i(TAG, "Continuation #${conv.continuationCount}: listening on ${waitMs}ms after '${text.takeLast(60)}'")
            conv.inContinuation = true
            conv.wakeToSttTransitionInFlight = true
            scheduleSttStart(250L)
            return
        }
        flushUtterance()
    }

    /** The rest of a reply's phone commands, run one by one as each result is spoken (DirectiveQueue). */
    private val directiveQueue = DirectiveQueue()

    /** A cancel, a call, an error ending or voice mode off: the commands still queued from the reply are not run. */
    private fun dropQueuedDirectives(why: String) {
        directiveQueue.drop().takeIf { it > 0 }?.let { AppLogger.i(TAG, "$why: $it queued phone directive(s) dropped") }
    }

    /** The next queued command of the reply, if any: true when it was started. */
    private fun runQueuedDirective(): Boolean {
        val d = directiveQueue.next() ?: return false
        AppLogger.i(TAG, "Next phone directive of the reply (${directiveQueue.size} after it)")
        cueHandler.post { runPhoneDirective(d) }
        return true
    }

    /**
     * The assistant's reply ended in [[do: start the stopwatch]]: the phone runs that phrase as if it
     * had been said. the assistant had answered "I can't, the phone does that", which made no sense
     * to someone talking to the phone.
     */
    private fun runPhoneDirective(phrase: String) {
        // A get directive carries a contact name or message words: only its group reaches the log.
        val logged = app.wakelark.commands.PhoneData.parse(phrase)?.let { "get ${it.group.word}" } ?: phrase.take(60)
        AppLogger.i(TAG, "Phone directive from the assistant: $logged")
        conv.pendingUtterance.setLength(0)
        conv.pendingUtterance.append(phrase)
        conv.directiveFlush = true
        flushUtterance()
    }

    /**
     * A message typed on the screen (spec section 10): the same routing as a spoken utterance once endpointing is
     * done, so phone commands run on the phone and the rest goes to the assistant with the photos from PendingAttachments.
     * The reply is spoken only with voice mode on, and no follow-up mic opens after it ([typedTurn]).
     */
    private fun onTypedTurn(raw: String) {
        val text = raw.trim()
        if (text.isEmpty() && app.wakelark.util.PendingAttachments.count.value == 0) return
        sleepRunner.sleepTimerRestart("typed")
        // The engines are still loading: kept, and sent from loadAndStartEngines.
        if (!::wakeWordEngine.isInitialized) { conv.typedQueue = TypedTurn.queue(conv.typedQueue, text); return }
        // A turn is running: this one goes after it (startFollowUpListening or returnToWakeWordListening sends it).
        if (conv.turnInFlight || conv.streamingJob?.isActive == true) {
            conv.typedQueue = TypedTurn.queue(conv.typedQueue, text)
            AppLogger.i(TAG, "Typed message queued behind the turn in flight (${text.length} chars)")
            return
        }
        val speaks = TypedTurn.speaks(true, voiceModeEnabled)
        AppLogger.i(TAG, "Typed turn: ${text.length} chars, reply ${if (speaks) "spoken" else "shown"}")
        if (conv.isVoiceActive) {
            // A listening window open for speech gives way to the typed words.
            cueHandler.removeCallbacks(continuationTimeoutRunnable)
            conv.inContinuation = false
            conv.discardNextResult = true
            stopSttQuietly()
            abortPendingSttStart()
            bargeIn.disarmBargeIn()
        } else if (speaks) {
            try { wakeWordEngine.stop() } catch (_: Exception) { }
            requestSpeechFocus()
            conv.isVoiceActive = true
        }
        conv.typedTurn = true
        // A question shown in the chat can be answered by typing one of its options ("Apply").
        if (conv.pendingQuestion == null) conv.pendingQuestion = app.wakelark.alerts.Alerts.typedQuestion(app.wakelark.alerts.AlertCenter.kept(this), System.currentTimeMillis() / 1000)
        if (text.isEmpty()) {
            // A photo on its own: nothing to route, it goes to the assistant.
            conv.turnInFlight = true
            lifecycleScope.launch { sendToAssistantAndSpeak(text) }
            return
        }
        conv.pendingUtterance.setLength(0)
        conv.pendingUtterance.append(text)
        flushUtterance()
    }

    /** Sends what was typed while a turn was running or the engines were loading. True when there was something. */
    private fun runQueuedTyped(): Boolean {
        val next = conv.typedQueue ?: return false
        conv.typedQueue = null
        onTypedTurn(next)
        return true
    }

    private fun expireHeldTurn() {
        val h = conv.heldTurn ?: return
        if (!OfflineTurn.expired(h.atMs, SystemClock.elapsedRealtime())) return
        conv.heldTurn = null
        conv.expiredUnsaid = true
        AppLogger.w(TAG, "Offline turn expired after ${OfflineTurn.EXPIRY_MS / 60000} min, dropped (${h.text.length} chars)")
        lifecycleScope.launch(Dispatchers.IO) { chatHistoryManager.appendAssistantMessage(OfflineTurn.EXPIRED_LINE) }
    }

    /** Sends the held turn when the server answers the health check and nothing else is running. Waits otherwise; the idle path calls it again. */
    private fun sendHeldIfReady() {
        val h = conv.heldTurn ?: return
        expireHeldTurn()
        if (conv.heldTurn == null) return
        val healthy = connectionMonitor.state.value is ConnectionMonitor.ConnectionState.Connected
        val busy = !::wakeWordEngine.isInitialized || conv.turnInFlight || conv.streamingJob?.isActive == true || conv.isVoiceActive ||
            CallState.inCall(this) || midFlow() || conv.typedQueue != null
        if (!OfflineTurn.mayResend(healthy, busy)) return
        conv.heldTurn = null
        cueHandler.removeCallbacks(heldExpiryRunnable)
        AppLogger.i(TAG, "Offline turn: server is back, sending (${h.text.length} chars, id ${h.id.take(8)})")
        conv.resendHeld = h
        onTypedTurn(h.text)
    }

    /** The turn is a typed one: its reply is shown only, with voice mode off. Ends the turn the way the end of speech would. */
    private fun speakSilently(text: String) {
        directiveLog.finish(text)
        val next = conv.afterSpeaking
        conv.afterSpeaking = null
        conv.turnInFlight = false
        if (next != null) cueHandler.post { next() } else returnToWakeWordListening()
    }

    /**
     * The utterance dispatcher. Every finished utterance, typed turn and phone directive ends here.
     * The order of the checks below is the contract. Moving a check up or down changes which command wins.
     *  1. Strip the spoken cue echo and a repeated wake phrase. A wake phrase with nothing after it reopens the mic.
     *  2. Words that end or close: the answer to "Want me to carry on?", a false wake dismissed, and
     *     "that's all" closing a kept-open conversation. Inside a text or call flow, end words become "cancel".
     *  3. No words inside a countdown, or after an interruption of a held reply (the reply resumes).
     *  4. Reply controls: go back, skip, repeat, pause and resume, for a held reply or one just finished.
     *  5. Other blank results: the open text question asked again, a recognizer failure said, the
     *     follow-up window reopened, or the conversation ended.
     *  6. Answers to questions already open and early commands: the location question, the parking offer,
     *     message mute, the app command question, the call flow, the text flow and a question read from an alert.
     *  7. Phone commands: the chat's audio player, phone data and model directives, screens and settings,
     *     alerts, wake calibration, then everything Claim.of picks (timers, reminders, media, camera, photo and more).
     *  8. In camera mode the words go to the look call. A directive nothing recognized gets a spoken refusal.
     *  9. Anything left goes to the server, after the ask-first location check.
     */
    private fun flushUtterance() {
        val directive = conv.directiveFlush
        conv.directiveFlush = false
        conv.turnFromDirective = directive
        // A new request from the user ends the commands still queued from the last reply.
        if (!directive) directiveQueue.drop().takeIf { it > 0 }?.let { AppLogger.i(TAG, "New request: $it queued phone directive(s) dropped") }
        // Settings, Phone commands. Read per utterance so a switch applies at once; the
        // assistant's own [[do: ...]] passes every switch (commands/PhoneCommands.kt).
        val on = commandSwitches(directive)
        conv.inContinuation = false
        cueHandler.removeCallbacks(continuationTimeoutRunnable)
        // The spoken "Listening." cue plays while the mic is open, so on speakerphone the
        // recognizer can catch it as the first word. Strip it.
        val strippedText = conv.pendingUtterance.toString().replace(leadingCueEcho(), "").trim()
        // A wake phrase heard inside a follow-up window (even misheard a little) is a fresh wake, not a command:
        // "hey isaac" came back as "cancel" and closed the window.
        val afterWake = if (conv.inFollowUp && !directive) app.wakelark.wakeword.WakePhraseText.afterPhrase(strippedText, settingsManager.getWakePhrase()) else null
        val heardText = afterWake ?: strippedText
        turnWords = heardText
        turnWordsAt = SystemClock.elapsedRealtime()
        // "I'm done" or "goodbye" inside a text or call flow ends it: the flows know cancel, never mind and
        // forget it, and would take these as the message (BRG-5).
        val flowBusy = textFlow.state != TextReplyFlow.State.IDLE || callFlow.state != CallFlow.State.IDLE || conv.textCountdown || conv.callCountdown
        val text = if (flowBusy && MediaCommand.isEndPhrase(forParsing(heardText))) "cancel" else heardText
        conv.pendingUtterance.setLength(0)
        val promoted = conv.utterancePromoted
        conv.utterancePromoted = false
        conv.continuationCount = 0
        val hadWords = conv.heardWordsThisUtterance
        conv.heardWordsThisUtterance = false
        if (afterWake != null && heardText.isBlank()) {
            AppLogger.i(TAG, "Follow-up: the wake phrase was heard (\"${strippedText.take(40)}\"), listening again")
            conv.pendingListenCue = settingsManager.getWakeSound()
            conv.followUpDeadline = SystemClock.elapsedRealtime() + followUpWindowMs()
            conv.wakeToSttTransitionInFlight = true
            scheduleSttStart(250L)
            return
        }
        // A final with words and no partial before it ("pause", "stop"): the confirm window must not resume over it.
        if (text.isNotBlank()) talkOverJudge.clear()
        // "You had a call. Want me to carry on?" (Interruptions): yes goes on from the held sentence, no drops it.
        if (conv.carryOnOffered && text.isNotBlank()) {
            conv.carryOnOffered = false
            when (CarryOnAnswer.parse(forParsing(text))) {
                CarryOnAnswer.Answer.YES -> { chatHistoryManager.appendUserMessage(text); held.resumeHeldReply(); return }
                CarryOnAnswer.Answer.NO -> { chatHistoryManager.appendUserMessage(text); held.dropHeldReply("declined after the call"); endConversation(); return }
                null -> Unit
            }
        }
        val freshWake = conv.firstAfterWake
        if (text.isNotBlank()) conv.firstAfterWake = false
        if (text.isNotBlank() && KeepListening.dismissesFalseWake(freshWake, directive, forParsing(text))) { dismissFalseWake(forParsing(text)); return }
        // Keep listening after replies: "that's all" closes the kept-open conversation with the end tone.
        if (text.isNotBlank() && KeepListening.closesWindow(conv.inFollowUp, directive, forParsing(text))) {
            AppLogger.i(TAG, "Keep listening: the user closed it")
            chatHistoryManager.appendUserMessage(text)
            chatHistoryManager.appendAssistantMessage(KeepListening.END_LINE)
            held.dropHeldReply("conversation closed")
            // Speak the line before the end tone; otherwise the mic reopens under the model's last word.
            conv.turnInFlight = true
            conv.afterSpeaking = { endConversation() }
            speakLocal(KeepListening.END_LINE)
            return
        }
        if (text.isBlank() && (conv.textCountdown || conv.callCountdown)) {
            // Inside "Sending to Alex." / "Calling Natalie.": words the recognizer could not
            // make out mean the user spoke over it, so stop; plain silence keeps the countdown going.
            if (hadWords) {
                AppLogger.i(TAG, "Countdown: unclear words — cancelled")
                conv.textCountdown = false; conv.callCountdown = false
                cueHandler.removeCallbacks(textCountdownRunnable)
                chatHistoryManager.appendAssistantMessage("Cancelled.", fromTexts = true)
                cancelWithTone()
                return
            }
            val left = conv.countdownDeadline - SystemClock.elapsedRealtime()
            if (conv.countdownDeadline != 0L && left <= 0L) { textCountdownRunnable.run(); return }
            AppLogger.d(TAG, "Countdown: recognizer ended early — re-listening (${left}ms left)")
            conv.pendingListenCue = null
            conv.wakeToSttTransitionInFlight = true
            scheduleSttStart(250L)
            return
        }
        if (text.isBlank() && HeldReplyRules.mayAutoResume(hasHeldReply, conv.pausedByUser) && !textFlow.awaitingAnswer && !conv.textCountdown && !conv.callCountdown) {
            AppLogger.i(TAG, "No words after the interruption — resuming")
            held.resumeHeldReply()
            return
        }
        // "Go back", "skip ahead", "repeat that" move inside the reply while there is one to
        // move in; otherwise the same words go on to the player's media commands below.
        if (text.isNotBlank() && on(PhoneCommand.REPLY_CONTROLS) && !textFlow.awaitingAnswer && callFlow.state == CallFlow.State.IDLE && !conv.textCountdown && !conv.callCountdown) {
            ReplySeek.claimsFor(forParsing(text), hasHeldReply, held.replyFinishedInFollowUp())?.let { seek ->
                if (ReplySeek.mayRun(promoted)) { held.seekReply(text, seek); return }
                // A half-heard guess must not move the reply: keep it held, paused, for "resume".
                if (hasHeldReply) {
                    AppLogger.i(TAG, "Reply seek $seek ignored: the words were a promoted partial, reply stays held")
                    pauseHeldReply()
                    return
                }
            }
        }
        // An answer inside a text or call flow ("read it", "yes", a dictated reply) is not a new
        // request: a paused reply waits through the flow so "resume" still works after a text came
        // in. Words the flow does not take drop it at Step.NotMine below.
        val inPhoneFlow = textFlow.awaitingAnswer || conv.textCountdown || conv.callCountdown || callFlow.state != CallFlow.State.IDLE
        if (text.isNotBlank() && hasHeldReply) {
            when (if (on(PhoneCommand.REPLY_CONTROLS)) ReplyHold.parse(forParsing(text)) else null) {
                ReplyHold.RESUME -> { chatHistoryManager.appendUserMessage(text); held.resumeHeldReply(); return }
                ReplyHold.PAUSE -> { chatHistoryManager.appendUserMessage(text); pauseHeldReply(); return }
                null -> if (!inPhoneFlow) held.dropHeldReply("new request")
            }
        }
        // A new request of any kind ends the last reply: "go back" after a timer answer must
        // not replay an older reply.
        if (text.isNotBlank() && !inPhoneFlow) { conv.replyLog.clear(); conv.replyLogDone = false }
        if (text.isBlank() && textFlow.awaitingAnswer && sttEngine.lastHeardSpeech == true) {
            textFlow.repeatQuestion()?.let { again ->
                AppLogger.i(TAG, "Texts: speech with no words at ${textFlow.state} — asking again")
                chatHistoryManager.appendAssistantMessage(again, fromTexts = true)
                speakLocal(again)
                return
            }
        }
        if (text.isBlank()) {
            // The recognizer itself failed on the network: say so once and end,
            // instead of re-listening into a dead link or ending with a bare tone.
            val engine = sttEngine
            val failureLine = if (engine.lastEndpoint == "error") SttErrorLine.forCode(engine.lastErrorCode) else null
            if (failureLine != null) {
                AppLogger.i(TAG, "Speech recognition failed (code ${engine.lastErrorCode}) — saying so and ending")
                errorStreak.miss()
                chatHistoryManager.appendAssistantMessage(failureLine)
                conv.afterSpeaking = { endConversation() }
                speakLocal(failureLine)
                return
            }
            val remaining = conv.followUpDeadline - SystemClock.elapsedRealtime()
            val heardSpeech = sttEngine.lastHeardSpeech == true
            // Camera mode: the question was asked about what the camera saw then; keep that frame for the retry.
            if (CameraMode.isActive && heardSpeech) {
                val nowMs = SystemClock.elapsedRealtime()
                look.retryFrame.hold(CameraMode.frames?.frame(if (look.lastSpeechEndMs > 0L) look.lastSpeechEndMs else nowMs), nowMs)
                AppLogger.i(TAG, "Camera mode: question came back with no words, frame held for the retry (${look.retryFrame.holding})")
            }
            val blankNext = BlankResult.next(conv.inFollowUp, conv.followUpDeadline != 0L, remaining, heardSpeech, conv.blankSpeechMisses, conv.speechReopenUsed)
            if (heardSpeech) conv.blankSpeechMisses++
            if (blankNext != BlankResult.Next.END) {
                // Google closed the mic early with nothing heard. Reopen for the rest of the window instead of
                // ending the conversation. When speech was heard but no words came back, say "didn't catch
                // that" first (per Cue style) so the user knows to repeat.
                var missedMs = 0L
                if (blankNext == BlankResult.Next.REOPEN_WITH_MISSED_CUE) {
                    AppLogger.i(TAG, "Follow-up: blank-with-speech — playing the missed cue, window reopens (${remaining}ms left)")
                    missedMs = playStateCue("missed", settingsManager.getEndSound())
                } else {
                    AppLogger.i(TAG, "Follow-up: " + (if (heardSpeech) "first blank-with-speech" else "recognizer ended early with no words") + " — re-listening silently (${remaining}ms left)")
                }
                if (heardSpeech && remaining < BlankResult.SPEECH_REOPEN_MS) {
                    conv.speechReopenUsed = true
                    extendFollowUp(BlankResult.SPEECH_REOPEN_MS + missedMs)
                    AppLogger.i(TAG, "Follow-up: speech with no words near the end of the window, ${BlankResult.SPEECH_REOPEN_MS + missedMs}ms more")
                }
                conv.pendingListenCue = null
                conv.wakeToSttTransitionInFlight = true
                scheduleSttStart(250L + missedMs)
            } else if (conv.inFollowUp) {
                endConversation()
            } else {
                // Tone mode played nothing here, so a miss was silent (t177): the end sound, as Google Assistant does.
                // Hold the headset until the cue has played (CUE-9), as the end of a conversation does.
                val cueMs = playStateCue("missed", settingsManager.getEndSound())
                returnToWakeWordListening(releaseAudioAfterMs = CueTiming.releaseAfterMs(cueMs))
            }
            return
        }
        // Words were heard: the question (if any) was answered. The failure streak is reset here and
        // handed back only if the words go to the server, whose outcome then decides (END-6).
        val carriedErrors = errorStreak.count
        errorStreak.reset()
        conv.questionMisses = 0
        conv.blankSpeechMisses = 0
        conv.textCountdown = false
        conv.callCountdown = false
        cueHandler.removeCallbacks(textCountdownRunnable)
        // The words are being acted on: the follow-up window must not fire in the middle of the reply.
        cueHandler.removeCallbacks(followUpNoSpeechRunnable)
        if (answerLocationAsk(text)) return
        if (parking.answerParkingOffer(text)) return
        if (handleMessageMute(text, on)) return
        if (textFlow.state == TextReplyFlow.State.IDLE && callFlow.state == CallFlow.State.IDLE && !conv.textCountdown && !conv.callCountdown && appCommands.answer(text)) return
        if (callVoice.handleCallStep(text, on)) return
        // Text-message replies are handled on the phone, word for word; the model never sees them.
        // With texts switched off, only a flow the phone itself started (an announced message) runs.
        val before = textFlow.state
        // "No", "stop", "not now" while a message is announced or read stops it at once (AnnounceStop).
        val step = if (textFlow.interrupt(text)) TextReplyFlow.Step.Cancelled
            else if (textFlow.state == TextReplyFlow.State.IDLE && !on(PhoneCommand.TEXTS)) TextReplyFlow.Step.NotMine
            else textFlow.handle(text, classify = forParsing(text))
        if (textFlow.state != before) AppLogger.i(TAG, "Texts: $before -> ${textFlow.state}")
        // On-phone chat only (chat_history.json is never uploaded), so the exchange shows
        // in the transcript and the draft is on screen before it goes. Marked fromTexts so
        // "Clear message history" can remove these lines alone.
        when (step) {
            is TextReplyFlow.Step.Say -> {
                chatHistoryManager.appendUserMessage(text, fromTexts = true)
                // Settings "Show message text in chat": off keeps the words of a message out of the chat.
                val shownLine = if (textFlow.lastSayHasBody && !settingsManager.isShowMessageText()) "Message read aloud."
                    else TextReplyFlow.shown(step.text)
                chatHistoryManager.appendAssistantMessage(shownLine, fromTexts = true)
                // "Sent." ends it: reopening the mic after it read as one more question.
                if (textFlow.sentJustNow) conv.afterSpeaking = { endConversation() }
                speakLocal(step.text)
                return
            }
            is TextReplyFlow.Step.Countdown -> {
                chatHistoryManager.appendUserMessage(text, fromTexts = true)
                chatHistoryManager.appendAssistantMessage(TextReplyFlow.shown(step.text), fromTexts = true)
                conv.textCountdown = true
                conv.countdownDeadline = 0L
                speakLocal(step.text)
                return
            }
            TextReplyFlow.Step.Cancelled -> {
                chatHistoryManager.appendUserMessage(text, fromTexts = true)
                chatHistoryManager.appendAssistantMessage("Cancelled.", fromTexts = true)
                conv.inFollowUp = false
                cueHandler.removeCallbacks(followUpNoSpeechRunnable)
                stopSttQuietly()
                // "No" to a text is a refusal of that text: a held reply carries on, else Keep listening stays open.
                val after = TextDeclineEnd.next(TextReplyFlow.isNo(forParsing(text)), hasHeldReply, settingsManager.isKeepListening(), voiceModeEnabled)
                AppLogger.i(TAG, "Texts: declined -> $after")
                if (after == TextDeclineEnd.Next.REOPEN && conv.isVoiceActive) cancelToneThenKeepListening() else cancelWithTone()
                return
            }
            TextReplyFlow.Step.NotMine -> if (inPhoneFlow && text.isNotBlank()) {
                held.dropHeldReply("new request")
                conv.replyLog.clear(); conv.replyLogDone = false
            }
        }
        // The answer to the question just read aloud. Whole words only, never from the assistant's tag; anything else clears it.
        conv.pendingQuestion?.let { q ->
            conv.pendingQuestion = null
            if (!directive) app.wakelark.alerts.Alerts.answerIndex(forParsing(text), q.options)?.let { i -> alertVoice.runAnswerQuestion(text, q, i); return }
        }
        // A setting just changed on screen (runSetSetting) and the conversation goes on: back to the chat.
        if (conv.chatAfterSettingShown && !directive) { conv.chatAfterSettingShown = false; openScreen(app.wakelark.ui.MainActivity::class.java) }
        // "Yes start the stopwatch" (answering the assistant's "did you mean...") went to the assistant, who
        // said the phone does it. The yes is not part of the command.
        val cmdText = text.replace(AFFIRM_PREFIX, "").ifBlank { text }
        val parseText = forParsing(cmdText)
        // Any words after a timer was spoken count as heard: stop repeating it. One not spoken
        // yet (it finished mid-turn) stays queued unless this is "stop" / "got it" (TimerRinging).
        // Never on a directive turn: that text is the assistant's, not the user answering.
        val wasRinging = TimerAnnouncer.mayAcknowledge(directive) && timers.ringingTimers.isNotEmpty() &&
            timers.acknowledgeTimers(TimerCommand.isStopAlarm(parseText))
        if (CameraMode.isActive) CameraMode.lastActivityMs = SystemClock.elapsedRealtime()
        appCommands.refresh()
        phoneControls.cancelPending()
        // The chat's audio player (ui/ChatAudio.kt): "play the podcast", and while a file is loaded "pause", "resume",
        // "back 30 seconds". Before the media commands and not behind their switch: that switch is about other apps.
        app.wakelark.commands.ChatAudioCommand.parse(parseText, hasCard = true, loaded = app.wakelark.ui.ChatAudio.loaded)?.let { cmd ->
            val path = if (cmd is app.wakelark.commands.ChatAudioCommand.Play) latestAudioPath() else app.wakelark.ui.ChatAudio.state.value.path
            if (path != null) { runChatAudio(text, cmd, path, directive); return }
        }
        // "[[do: get contacts sam]]" / "[[do: get messages from sam]]": phone-only data the assistant asks for (commands/PhoneData).
        if (directive) app.wakelark.commands.PhoneData.parse(cmdText)?.let { runPhoneData(it); return }
        // "[[do: show model <url>]]": the assistant started the CAD viewer and sends its URL. Directive only: a URL the user
        // typed is not the server's. The text, not parseText, which is lowercased and stripped of punctuation.
        if (directive) app.wakelark.ui.ModelTag.showUrl(cmdText)?.let { url ->
            beginResult("show_model")
            sayThenOpen(getString(R.string.model_opening_line), app.wakelark.ui.ScreenCommand.LOCKED_LINE) {
                try { app.wakelark.ui.ModelTag.open(this, url) } catch (e: Exception) { AppLogger.w(TAG, "could not open the model viewer: ${e.message}") }
            }
            return
        }
        // "Show my alarms" / "open alarms and timers": the Alarms & timers screen (alarms/AlarmsScreenCommand).
        if ((on(PhoneCommand.ALARMS) || on(PhoneCommand.TIMERS)) && app.wakelark.alarms.AlarmsScreenCommand.matches(parseText)) {
            runOpenScreen(text, directive, "open_alarms", app.wakelark.alarms.AlarmsScreenCommand.OPENING_LINE, app.wakelark.ui.AlarmsTimersActivity::class.java); return
        }
        // "Take me to the chat", "show my alerts", "go to settings" (ui/ScreenCommand), before a setting called "chat" can claim it.
        app.wakelark.ui.ScreenCommand.parse(parseText)?.let { runOpenScreen(text, directive, "open_screen", it.line, it.activity); return }
        if (app.wakelark.ui.ScreenCommand.isPermissions(parseText)) {
            beginResult("open_permissions")
            if (!directive) userLine(text)
            sayThenOpen(app.wakelark.ui.ScreenCommand.PERMISSIONS_LINE, app.wakelark.ui.ScreenCommand.LOCKED_LINE) {
                app.wakelark.navigation.ActivityStarter.start(this, Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return
        }
        // "Open <setting> settings" and [[do: open setting <label>]] (settings/SettingsNavigator).
        app.wakelark.settings.SettingsOpenCommand.parse(parseText)?.let { if (settingsVoice.runOpenSetting(text, it, fromAssistant = directive)) return }
        // "Make replies longer" / "set reply length to medium" (settings/ReplyLength): the one spoken change to a setting.
        app.wakelark.settings.ReplyLengthCommand.parse(parseText)?.let { settingsVoice.runReplyLength(text, it, fromAssistant = directive); return }
        // "Set sleep timer to 2 hours", "turn off keep listening", "mark the car as not private" (settings/SettingVoice).
        app.wakelark.settings.SettingVoice.parse(parseText)?.let { if (settingsVoice.runSetSetting(text, it, fromAssistant = directive)) return }
        // "What are my alerts" (alerts/Alerts): the last 12 hours, read from the phone's own list.
        if (!directive && app.wakelark.alerts.Alerts.isAskCommand(parseText)) { alertVoice.runAskAlerts(text); return }
        if (app.wakelark.wakeword.WakeCalibrateCommand.matches(parseText)) { runWakeCalibration(text); return }
        var claim = CommandClaim.of(parseText, on, CameraMode.isActive, CameraMode.isOpen, startsConversation = !conv.inFollowUp,
            shareLocation = location.nearbyGoesToAssistant(parseText), directive = directive)
        // The assistant asking for the list while Alarms and timers is not shared gets the not-shared line, not the
        // list (QA v0.81: [[do: list my alarms]] read the alarm out). The owner asking the phone still hears it.
        if (directive && !settingsManager.isShareAlarmsTimers() &&
            ((claim as? CommandClaim.Timer)?.cmd is TimerCommand.Query || (claim as? CommandClaim.Alarm)?.cmd == app.wakelark.alarms.AlarmCommand.Query)) {
            AppLogger.i(TAG, "Phone data not shared: alarms and timers")
            beginResult((if (claim is CommandClaim.Alarm) PhoneCommand.ALARMS else PhoneCommand.TIMERS).id)
            userLine(text)
            sayLocal(ALARMS_NOT_SHARED)
            return
        }
        (claim as? CommandClaim.Timer)?.let { c ->
            val reply = timers.timerReply(c.cmd, wasRinging, TimerCommand.isStopAlarm(parseText))
            if (reply != null) {
                beginResult(PhoneCommand.TIMERS.id)
                userLine(text)
                sayLocal(reply)
                return
            }
            // "Stop" with no timer ringing: not a timer command after all.
            claim = CommandClaim.of(parseText, { it != PhoneCommand.TIMERS && on(it) }, CameraMode.isActive, CameraMode.isOpen, startsConversation = !conv.inFollowUp,
                shareLocation = location.nearbyGoesToAssistant(parseText), directive = directive)
        }
        (claim as? CommandClaim.Reminder)?.let { c ->
            val reply = timers.reminderReply(c.cmd)
            beginResult(PhoneCommand.REMINDERS.id)
            userLine(text)
            sayLocal(reply)
            return
        }
        // Two or more volume or flashlight commands in one breath: all run, the last one is reported.
        if (claim == null && !directive) CommandClaim.controlRun(parseText, on)?.let { all ->
            beginResult(all.last().command.id)
            all.dropLast(1).forEach { phoneControls.run(it, false) { _, _, _ -> } }
            runPhoneControl(text, all.last(), wasRinging)
            return
        }
        // The shared contract (DirectiveResult): a phone command or a directive ends in exactly one result line.
        val claimed = claim
        if (claimed != null) beginResult(claimed.command.id) else if (directive) beginResult("unknown")
        // Plain "play" with no player to resume: start the one music app that is known without asking (play/AppCommands).
        if ((claim as? CommandClaim.Media)?.cmd == MediaCommand.PLAY && appCommands.playBareIfNothingToResume(text)) return
        when (val c = claim) {
            is CommandClaim.Camera -> { look.runCameraModeCommand(text, c.cmd); return }
            CommandClaim.Help -> { runHelp(text); return }
            is CommandClaim.Parking -> { parking.runParking(text, c.cmd); return }
            is CommandClaim.Navigate -> { navigation.runNavigation(text, c.cmd); return }
            is CommandClaim.Nearby -> { navigation.runNearby(text, c.cmd); return }
            is CommandClaim.Play -> { appCommands.play(text, c.cmd); return }
            is CommandClaim.OpenApp -> { if (appCommands.open(text, c.cmd, fromAssistant = directive)) return; if (!directive) directiveLog.cancel() }
            is CommandClaim.Stopwatch -> {
                val reply = StopwatchManager.run(this, c.cmd)
                userLine(text)
                sayLocal(reply)
                return
            }
            is CommandClaim.Calendar -> { runCalendar(text, c.cmd); return }
            is CommandClaim.Photo -> {
                // The camera screen holds the camera while camera mode is on: a look is a frame
                // from it, and "take a photo" is saved through it rather than a second binding.
                when (app.wakelark.camera.PhotoRoute.of(CameraMode.isActive, CameraMode.isOpen, c.cmd is PhotoCommand.Look)) {
                    app.wakelark.camera.PhotoRoute.Use.ONE_SHOT -> photos.runPhotoCommand(cmdText, c.cmd)
                    app.wakelark.camera.PhotoRoute.Use.SCREEN_LOOK -> look.cameraLook(text)
                    app.wakelark.camera.PhotoRoute.Use.SCREEN_SAVE -> photos.cameraSavePhoto(text)
                    app.wakelark.camera.PhotoRoute.Use.PAUSED_SCREEN -> {
                        val say = app.wakelark.camera.PhotoRoute.PAUSED_LINE
                        userLine(text)
                        sayLocal(say)
                    }
                }
                return
            }
            is CommandClaim.Media -> {
                if (c.cmd == MediaCommand.STOP_LISTENING && !directive && !conv.inFollowUp && app.wakelark.commands.EndPhrases.isFalseWakeDismissal(parseText)) { dismissFalseWake(parseText); return }
                runMediaCommand(text, c.cmd, spoken = directive); return
            }
            is CommandClaim.Alarm, is CommandClaim.Volume, is CommandClaim.Flashlight -> { runPhoneControl(text, c, wasRinging); return }
            is CommandClaim.Screenshot -> { screenshots.runScreenshotCommand(text, c.cmd); return }
            is CommandClaim.Timer, is CommandClaim.Reminder, null -> Unit
        }
        if (CameraMode.isActive && !directive && !app.wakelark.camera.LookRoute.toAssistant(text)) {
            // Camera mode: what the user says goes with a frame to the look call, not to the assistant.
            app.wakelark.state.ActionLog.start("user", "camera_look", text)
            app.wakelark.state.PhoneStateSync.actionsChanged()
            look.cameraLook(text)
            return
        }
        if (CameraMode.isActive && !directive) AppLogger.i(TAG, "Camera mode: not about the view, straight to the assistant")
        if (directive) {
            // The assistant asked the phone to do this and nothing here recognized it: never bounce it back, and say so
            // (every directive gets a spoken result, so none goes unanswered).
            AppLogger.w(TAG, "Phone directive not recognized: ${heardText.take(60)}")
            if (directiveLog.pending() == null) beginResult("unknown")
            // A refusal is not the end of the exchange: the mic reopens for the next request.
            conv.afterSpeaking = { endOrKeepListening(force = true) }
            sayLocal(DirectiveResult.NO_HANDLER_LINE)
            return
        }
        // Ask first: a request that needs the phone's location waits for a spoken yes (location/LocationAsk).
        if (askLocationFirst(text)) return
        // "Thinking." marks the turn as taken, once, after any continuation.
        conv.turnInFlight = true
        errorStreak.restore(carriedErrors)
        playStateCue("thinking", settingsManager.getSttAcceptedSound())
        lifecycleScope.launch { sendToAssistantAndSpeak(text) }
    }

    private fun onSttReady() {
        // Screen and spoken cue now say "Listening" at the same moment: the screen used to
        // flip at wake detection, ~2 s before the mic was actually capturing (12:25:08 vs :10).
        // During a held turn (a fix) the mic only waits for "cancel": the screen keeps saying Thinking.
        if (!workWaiting) VoiceSessionState.setListening()
        awaitingReady = false
        cueHandler.removeCallbacks(sttReadyWatchdog)
        readyRetries = 0
        conv.pendingListenCue?.let { sound ->
            conv.pendingListenCue = null
            playStateCue("listening", sound)
        }
        if (conv.inContinuation) {
            cueHandler.removeCallbacks(continuationTimeoutRunnable)
            cueHandler.postDelayed(continuationTimeoutRunnable, continuationWindowMs)
        } else if (conv.textCountdown || conv.callCountdown) {
            // The 3 s start when the mic is open, not when "Sending to Alex." ends: the
            // recognizer takes ~1 s to come up and would eat most of the window.
            // A re-listen after an early recognizer end keeps the first deadline.
            cueHandler.removeCallbacks(followUpNoSpeechRunnable)
            cueHandler.removeCallbacks(textCountdownRunnable)
            val now = SystemClock.elapsedRealtime()
            if (conv.countdownDeadline == 0L) conv.countdownDeadline = now + settingsManager.getCountdownMs()
            cueHandler.postDelayed(textCountdownRunnable, (conv.countdownDeadline - now).coerceAtLeast(0L))
        } else if (conv.inFollowUp && conv.followUpDeadline == 0L) {
            // One hard deadline per follow-up, set at the first ready. Silent re-listens
            // (in flushUtterance) do not extend it.
            conv.followUpExtendedOnce = false
            conv.speechReopenUsed = false
            extendFollowUp(followUpWindowMs())
        }
    }

    // ===== Warm start and first-turn latency =====

    private val warmPolicy = WarmCall.Policy()
    /** The server's answer to the last warm call, and when it came (elapsedRealtime). */
    private var warmState: String? = null
    private var warmAtMs = 0L
    private var linkWasHealthy = false
    private var warmedOnce = false
    private var firstTurnLogged = false

    /**
     * Asks the server to have its assistant process ready (POST /v1/warm), so the first reply after
     * a start is not the 7 to 10 s one. Once a minute at most; a failed call changes nothing.
     */
    private fun warmServer(reason: WarmCall.Reason) {
        val url = settingsManager.getServerUrl()
        if (!warmPolicy.allow(SystemClock.elapsedRealtime(), url.isNotBlank())) return
        val previous = settingsManager.getPreviousResponseIdOrNull()
        val token = settingsManager.getApiToken()
        lifecycleScope.launch {
            val t0 = SystemClock.elapsedRealtime()
            val state = assistantApi.warm(url, token, previous)
            val took = SystemClock.elapsedRealtime() - t0
            AppLogger.i(TAG, "Warm call (${reason.label}): ${state ?: "no answer"} in ${took}ms")
            if (state != null) { warmState = state; warmAtMs = SystemClock.elapsedRealtime() }
        }
    }

    /** The health check changed: a link that came back (or the first one after a start) warms the server. */
    private fun onLinkState(state: ConnectionMonitor.ConnectionState) {
        val healthy = when (state) {
            is ConnectionMonitor.ConnectionState.Connected -> true
            is ConnectionMonitor.ConnectionState.Error -> false
            else -> return  // Connecting is a check in progress, not a change
        }
        val regained = WarmCall.networkRegained(linkWasHealthy, healthy)
        linkWasHealthy = healthy
        if (!regained) return
        warmServer(if (warmedOnce) WarmCall.Reason.NETWORK else WarmCall.Reason.APP_START)
        warmedOnce = true
    }

    /** From sending the request to the first reply text; the first turn after a start is logged as such, with the warm call it had. */
    private fun logFirstTextLatency(ms: Long) {
        val ago = if (warmState != null) SystemClock.elapsedRealtime() - warmAtMs else null
        AppLogger.i(TAG, WarmCall.Timing.line(!firstTurnLogged, ms, warmState, ago))
        firstTurnLogged = true
    }

    // ===== Voice button =====


    /**
     * The earbud, headset or car voice button (VoiceButtonActivity): the same as hearing the
     * wake phrase. While the assistant talks it interrupts him. It works with voice mode off too, so
     * the button can be the only way in, with no always-on listening.
     */
    private fun onVoiceButton(source: String) {
        conv.typedTurn = false
        sleepRunner.sleepTimerRestart("button")
        if (!::wakeWordEngine.isInitialized) {
            AppLogger.w(TAG, "Voice button ($source) before the engines were ready — starting them, the press runs when they are loaded")
            conv.pendingVoiceButton = true
            powerHolds.acquireWakeLock()
            loadAndStartEngines()
            return
        }
        if (conv.isVoiceActive) {
            val thinking = bargeIn.isThinking()
            val speaking = (conv.bargeInArmed && !conv.bargeInForThinking) || ttsEngine.state.value == app.wakelark.tts.AndroidTtsEngine.State.Speaking
            when (VoiceButtonAction.decide(voiceActive = true, thinking = thinking, speaking = speaking)) {
                VoiceButtonAction.INTERRUPT_SPEECH -> {
                    AppLogger.i(TAG, "Voice button ($source) while the assistant talks — interrupting")
                    if (conv.bargeInArmed && !conv.bargeInForThinking) talkOver.onBargeIn("voice button ($source)") else try { ttsEngine.stop() } catch (_: Exception) { }
                }
                else -> {
                    // Thinking or listening: the button cancels and the pending request is dropped (BRG-1, BRG-2).
                    AppLogger.i(TAG, "Voice button ($source) while ${if (thinking) "the assistant is thinking" else "listening"} — cancelling")
                    chatHistoryManager.appendAssistantMessage("Cancelled.")
                    cancelByUser()
                }
            }
            return
        }
        AppLogger.i(TAG, "Voice button ($source) — starting a conversation")
        try { wakeWordEngine.stop() } catch (_: Exception) { }
        onWakeWordDetected()
    }

    /** Settings word list: "heard = meant" fixes applied to every result (stt/WordFixes). */
    private var wordFixes = WordFixes.EMPTY

    // ===== Held replies (ReplyHold) =====



    /** Stops listening, ignoring a failure (the recognizer may already be stopped, or not created yet). */
    private fun stopSttQuietly() {
        try { sttEngine.stopListening() } catch (_: Exception) { }
    }

    /** Logged sentences must match what the voice queue keeps, or seek indexes drift from [AndroidTtsEngine.unspoken]. */
    private fun ttsWouldSpeak(s: String): Boolean = ttsEngine.wouldSpeak(s)

    private val hasHeldReply get() = held.hasHeldReply

    /**
     * Drop an STT start that is still on its way: the confirm-resume lands about 1.2 s after the
     * trigger, while the recognizer may not be ready yet. Left armed, the ready watchdog would
     * open the mic over the resumed reply and the 6 s fallback would end the conversation.
     */
    private fun abortPendingSttStart() {
        cueHandler.removeCallbacks(followUpNoSpeechRunnable)
        cueHandler.removeCallbacks(sttStartRunnable)
        cueHandler.removeCallbacks(startWhenLinkReady)
        cueHandler.removeCallbacks(sttReadyWatchdog)
        sttFallbackTimeoutRunnable?.let { cueHandler.removeCallbacks(it) }
        sttFallbackTimeoutRunnable = null
        awaitingReady = false
        conv.wakeToSttTransitionInFlight = false
        readyRetries = 0
    }

    /** "Pause": keep the rest for "resume" later, chirp so the user knows it took, and go back to the wake word. */
    private fun pauseHeldReply(keepListening: Boolean = false) {
        talkOverJudge.clear()
        talkOverJudge.clearNoiseResume()
        AppLogger.i(TAG, "Reply paused: ${conv.heldReply.size} sentences kept")
        conv.pausedByUser = true
        conv.heldAt = SystemClock.elapsedRealtime()
        conv.inFollowUp = false
        cueHandler.removeCallbacks(followUpNoSpeechRunnable)
        stopSttQuietly()
        if (keepListening && voiceModeEnabled) { startFollowUpListening(); return }
        chatHistoryManager.appendAssistantMessage("Paused. Say \"resume\" to pick it up.")
        val ms = cuePlayer.play(R.raw.ack_chirp_01, 1.0f, "tone(paused)")
        wakeWordEngine.resumeFromTts()
        returnToWakeWordListening(releaseAudioAfterMs = ms + 200L)
    }

    // ── talk-over judge (state and timers); TalkOver.kt acts on its verdicts ──────────

    private val talkOverJudge = TalkOverJudge(object : TalkOverJudge.Host {
        override fun now() = SystemClock.elapsedRealtime()
        override fun post(r: Runnable, delayMs: Long) { cueHandler.postDelayed(r, delayMs) }
        override fun cancel(r: Runnable) = cueHandler.removeCallbacks(r)
        override fun heardWords() = conv.heardWordsThisUtterance
        override fun lastSpeechBeginMs() = conv.lastSpeechBeginMs
        override fun holdsReply() = hasHeldReply
        override fun disarm() = bargeIn.disarmBargeIn()
        override fun onVerdict(v: TalkOverJudge.Verdict) = talkOver.onTalkOverVerdict(v)
    })

    // ===== Follow-up and ending a conversation =====

    /**
     * After the assistant finishes speaking: reopen the mic for a reply, no wake word needed. [afterReply]: the line was a
     * reply, so with Keep listening off it ends the conversation unless it asked something or the phone's own question is open.
     */
    private fun startFollowUpListening(afterReply: Boolean = false) {
        // The voice stopped for a talk-over still being judged: the verdict decides what comes next.
        if (talkOverJudge.speakingDone()) return
        conv.lateWords?.let { words ->
            conv.lateWords = null
            AppLogger.i(TAG, "Follow-up: sending the words said after the last send")
            bargeIn.disarmBargeIn()
            conv.isVoiceActive = true
            conv.discardNextResult = false  // the stray it was waiting for was these words
            onUtterance(words)
            return
        }
        // A message typed during the reply goes now; a typed turn ends with its reply (spec section 10). A question still open on the phone needs the mic.
        val wasTyped = conv.typedTurn
        conv.typedTurn = false
        if (!midFlow()) {
            if (runQueuedDirective()) return
            if (runQueuedTyped()) return
            if (wasTyped) { AppLogger.i(TAG, "Typed turn over — no follow-up mic"); returnToWakeWordListening(); return }
        }
        val asked = conv.announcementAsks
        conv.announcementAsks = false
        if (afterReply && !asked && !midFlow() && !KeepListening.reopenAfterReply(settingsManager.isKeepListening(), ttsEngine.lastLine)) {
            AppLogger.i(TAG, "Keep listening off: the reply asked nothing — conversation over")
            endConversation()
            return
        }
        bargeIn.disarmBargeIn()
        AppLogger.i(TAG, "Follow-up: reopening mic for ${followUpWindowMs()}ms")
        conv.inFollowUp = true
        conv.firstAfterWake = false
        conv.followUpDeadline = 0L
        conv.isVoiceActive = true
        conv.wakeToSttTransitionInFlight = true
        // The mic is open through "Sending to Alex." so "cancel" works, but a listening cue
        // there sounded like a new question.
        // A talk-over still being confirmed plays no cue: if it was only noise, the reply resumes unannounced.
        conv.pendingListenCue = if (conv.textCountdown || conv.callCountdown || talkOverJudge.probationActive) null else settingsManager.getWakeSound()
        // Screen shows Listening only once the mic is ready (onSttReady).
        foreground.update(getString(R.string.notification_listening))
        scheduleSttStart(150L)
        val fallback = Runnable {
            conv.wakeToSttTransitionInFlight = false
            AppLogger.w(TAG, "Follow-up: recognizer never became ready — ending conversation")
            endConversation()
        }
        sttFallbackTimeoutRunnable = fallback
        cueHandler.postDelayed(fallback, 6000L)
    }

    /** Conversation over: end tone, drop the headset mic link, back to the wake word. */
    private fun endConversation(): Long {
        conv.inFollowUp = false
        conv.lateWords = null
        cueHandler.removeCallbacks(followUpNoSpeechRunnable)
        val cueMs = if (conv.typedTurn) 0L else playStateCue("stopped", settingsManager.getEndSound())
        stopSttQuietly()
        wakeWordEngine.resumeFromTts()
        // Releasing the Buds mid-cue moved the audio off the headset, so the user never heard
        // "Stopped listening.". Hold the link until the cue is done.
        returnToWakeWordListening(releaseAudioAfterMs = CueTiming.releaseAfterMs(cueMs))
        return CueTiming.releaseAfterMs(cueMs)
    }

    /**
     * Drops the request in flight and whatever is being said, and plays the cancel tone. The
     * voice button while thinking or listening (BRG-1, BRG-2). Speech is stopped with an empty
     * hook so its end does not reopen the mic.
     */
    private fun cancelByUser() {
        dropPendingTurn()
        cancelWithTone()
    }

    /** Stops the server request, any held reply and any speech, without letting the end of speech reopen the mic. */
    private fun dropPendingTurn() {
        dropQueuedDirectives("Turn dropped")
        conv.streamingJob?.cancel()
        conv.streamingJob = null
        VoiceSessionState.clearPartialReply()
        assistantApi.cancelActive()
        // A timer waiting behind a "Still working on it." line must not be spoken into a cancelled turn.
        timers.timerAnnouncer.clear()
        held.dropHeldReply("cancelled")
        tick.stopProcessingTickLoop()
        stopSttQuietly()
        if (ttsEngine.state.value == app.wakelark.tts.AndroidTtsEngine.State.Speaking) {
            conv.afterSpeaking = {}
            try { ttsEngine.stop() } catch (_: Exception) { }
        }
    }

    /**
     * Ends the conversation on repeated failure or a stalled listen: the error tone (a low single
     * note), pending reply and request dropped.
     */
    private fun endWithErrorTone(why: String, cancelRequest: Boolean = true) {
        AppLogger.w(TAG, "Ending the conversation with the error tone: $why")
        dropQueuedDirectives("Error ending")
        conv.inFollowUp = false
        cueHandler.removeCallbacks(followUpNoSpeechRunnable)
        if (cancelRequest) dropPendingTurn() else stopSttQuietly()
        wakeWordEngine.resumeFromTts()
        val ms = cuePlayer.play(R.raw.error_tone, 1.0f, "tone(error)")
        errorStreak.reset()
        returnToWakeWordListening(releaseAudioAfterMs = CueTiming.releaseAfterMs(ms))
    }

    /** The STT's audio-focus request was refused: a call is the usual reason. */
    private fun onFocusRefused(result: Int) {
        when (AudioFocusPolicy.decide(result, CallState.inCall(this))) {
            AudioFocusPolicy.Verdict.ABORT_FOR_CALL -> if (conv.isVoiceActive) callHold.abortForCall("audio focus refused during a call")
            else -> AppLogger.w(TAG, "Listening without audio focus (result=$result); continuing")
        }
    }

    private var readyRetries = 0
    private var awaitingReady = false

    /**
     * Every STT start must reach onReadyForSpeech within READY_WATCHDOG_MS. With the
     * screen off, a follow-up start got error 11 (speech service
     * disconnected), the Listening state had already cleared the old fallback timer,
     * and the app sat dead until the user picked up the phone. Now: one retry, then end
     * the conversation cleanly so the wake word re-arms.
     */
    private val sttReadyWatchdog: Runnable = Runnable {
        if (readyRetries < 1) {
            readyRetries++
            AppLogger.w(TAG, "STT not ready after ${READY_WATCHDOG_MS}ms — retrying once")
            stopSttQuietly()
            // The retry always rebuilds: a recognizer that never became ready is suspect.
            sttEngine.needsReload = true
            cueHandler.postDelayed(sttStartRunnable, 500L)
        } else {
            AppLogger.e(TAG, "STT never became ready after retry — ending conversation")
            readyRetries = 0
            conv.pendingUtterance.setLength(0)
            endConversation()
        }
    }

    private var linkWaitStartedAt = 0L

    /**
     * Opens the recognizer only once the Buds call link is up. A
     * recognizer started 10 ms before SCO connected never became ready, and the 3 s
     * watchdog retry made the wake-to-"Listening" gap 5 to 6 s. Polls every 100 ms after
     * the 850 ms handoff gap, gives up waiting after 2.5 s, then settles 200 ms.
     */
    private val startWhenLinkReady: Runnable = object : Runnable {
        override fun run() {
            if (!conv.isVoiceActive) return
            val waited = SystemClock.elapsedRealtime() - linkWaitStartedAt
            if (!ConversationAudio.linkReady(this@VoiceService) && waited < 2500L) {
                cueHandler.postDelayed(this, 100L)
                return
            }
            AppLogger.d(TAG, "Headset link ${if (waited < 2500L) "ready" else "not ready, starting anyway"} after ${waited}ms")
            cueHandler.postDelayed(sttStartRunnable, 100L)
        }
    }

    /** (Re)starts the recognizer after [delayMs], replacing a start already on its way. */
    private fun scheduleSttStart(delayMs: Long) {
        cueHandler.removeCallbacks(sttStartRunnable)
        cueHandler.postDelayed(sttStartRunnable, delayMs)
    }

    private val sttStartRunnable: Runnable = Runnable {
        AppLogger.d(TAG, "STT engine start — wake handoff gap elapsed")
        bargeIn.disarmBargeIn()
        if (!conv.inContinuation) conv.discardNextResult = false
        cueHandler.removeCallbacks(sttReadyWatchdog)
        cueHandler.postDelayed(sttReadyWatchdog, READY_WATCHDOG_MS)
        awaitingReady = true
        try {
            // Rebuild only after a hard error (see AndroidSttEngine.needsReload).
            sttEngine.let { if (it.needsReload) it.reloadRecognizer() }
            sttEngine.startListening()
        } catch (e: Exception) {
            conv.wakeToSttTransitionInFlight = false
            AppLogger.e(TAG, "Error starting STT after wake word", e)
        }
    }

    private val manualMicSafetyRunnable = Runnable {
        if (manualMicOverride) {
            AppLogger.w(TAG, "manualMicOverride safety reset — RESUME_MANUAL_MIC was likely lost")
            manualMicOverride = false
            if (!conv.isVoiceActive) {
                returnToWakeWordListening()
            }
        }
    }

    // ===== Lifecycle =====

    private val binder = VoiceBinder()

    inner class VoiceBinder : Binder() {
        fun getService(): VoiceService = this@VoiceService
    }

    /**
     * Builds the service. The notification channel comes first, because onStartCommand posts the foreground
     * notification on it. Then settings, the audio route watch, the speech engines, the server client and the
     * hooks from messages, calls and timers. Last come the collectors that mirror link, speech-engine and
     * headphone state into the conversation and the notification, and the charger receiver.
     */
    override fun onCreate() {
        super.onCreate()
        // 1. The notification channel, before anything can post on it.
        foreground.createChannel()
        
        AppLogger.i(TAG, "VoiceService created")

        // 2. Settings, voice mode and the alerts feed.
        settingsManager = SettingsManager.getInstance(this)
        settingsManager.registerChangeListener(settingsListener)
        app.wakelark.screenshot.ScreenAccessRestore.check(this)
        // CRITICAL: load voice mode preference BEFORE any engine or wake-word start uses it.
        // Class-level default is false to prevent accidental boot-start before settings are read.
        voiceModeEnabled = settingsManager.isVoiceModeEnabled()
        // Alerts from the server keep coming while voice mode is off (only the reading aloud needs it on).
        app.wakelark.alerts.AlertCenter.start(this) { showAlertsInChat(it); alertVoice.onAlerts(it) }

        // 3. The audio route watch: devices that connect or leave.
        headphoneDetector = HeadphoneDetector(this)
        // A car or hands-free link coming or going re-decides the Auto road-noise filter.
        try {
            val callback = object : android.media.AudioDeviceCallback() {
                override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>) {
                    if (conv.isVoiceActive) app.wakelark.audio.RouteSettle.mark(SystemClock.elapsedRealtime())
                    deviceTracker.onDevicesChanged()
                    applyFilterPolicy()
                    powerHolds.updateScreenHold("a device connected")
                    if (added.any { WakeFilterPolicy.handsFreeType(it.type) || it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET }) {
                        cueHandler.post { if (interruptions.headsetBack(SystemClock.elapsedRealtime(), hasHeldReply)) callHold.resumeHeldFromIdle("the headset came back") }
                    }
                }
                override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>) {
                    if (conv.isVoiceActive) app.wakelark.audio.RouteSettle.mark(SystemClock.elapsedRealtime())
                    // The device left: its next connect may hold an idle link again (LinkHold.QUICK_DROP_MS).
                    if (ConversationAudio.idleRefused && removed.any { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET }) ConversationAudio.idleRefused = false
                    // A hold on a headset that has gone is stale: drop it so idle wake and the next wake start clean.
                    if (!conv.isVoiceActive && removed.any { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO } &&
                        app.wakelark.audio.LinkHold.stale(ConversationAudio.holding, ConversationAudio.scoPresent(getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager))) {
                        AppLogger.i(TAG, "Headset left: releasing its voice link hold")
                        ConversationAudio.release(this@VoiceService, leaveMode = ConversationAudio.callOwnsMode(this@VoiceService), why = "the headset left")
                    }
                    applyFilterPolicy()
                    // Look at the devices again when one leaves, even with voice mode off. Otherwise its "mic was silent"
                    // mark stays set, and the next time it connects the whole session runs on the phone mic with no voice
                    // link. A device that leaves is forgiven here.
                    deviceTracker.onDevicesChanged()
                    powerHolds.updateScreenHold("a device left")
                }
            }
            (getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager).registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
            routeCallback = callback
            deviceTracker.onDevicesChanged()
            powerHolds.updateScreenHold("service start")
        } catch (e: Exception) { AppLogger.w(TAG, "route watch failed: ${e.message}") }
        // The device's mic rule also decides whether the conversation takes the headset's call link.
        ConversationAudio.useDeviceMic = {
            val connected = app.wakelark.audio.ConnectedDevices.read(this)
            val book = app.wakelark.settings.DeviceStore.load(settingsManager)
            val cur = book.current(connected)
            app.wakelark.audio.MicGuardState.onConnected(connected.map { it.id })
            book.decide(cur, connected, app.wakelark.audio.MicGuardState.isSilent(cur.id)).mic == app.wakelark.audio.Mic.DEVICE
        }
        chatHistoryManager = ChatHistoryManager(this)
        VoiceSessionState.setIdle()
        
        // 4. The speech engines, built with the saved settings.
        ttsEngine = AndroidTtsEngine(this, headphoneDetector, settingsManager).apply {
            setSpeechRate(settingsManager.getTtsSpeechRate())
            setPitch(settingsManager.getTtsPitch())
            setPreferredVoiceName(settingsManager.getTtsVoiceName())
        }
        sttEngine = AndroidSttEngine(this, recognizerOwner = "voice_service_stt").apply {
            setSilenceTimeout(settingsManager.getSilenceTimeout())
            answerPauseMs = settingsManager.getAnswerPauseMs()
            shortGraceMs = Patience.effective(settingsManager.getPatience()).quickCommandWaitMs
            sinceOwnActionMs = { SystemClock.elapsedRealtime() - lastOwnActionAt }
            wordFixes = WordFixes.parse(settingsManager.getWordFixes())
            extraHints = wordFixes.hints
            // The "speak now" cue plays only once the recognizer is really capturing. It
            // used to play at wake detection, ~1.5 s before capture began (850 ms handoff
            // gap + recognizer reload), so the first sentence after the tone was lost.
            onReadyForSpeechCallback = { cueHandler.post { onSttReady() } }
            // A start can hit error 11 within 2 ms of startListening and then sit out
            // the full 3 s watchdog before the retry, which makes the wake-to-"Listening"
            // gap 6 to 7 s. Retry as soon as the start dies.
            onStartFailedCallback = { cueHandler.post {
                if (awaitingReady && conv.isVoiceActive) {
                    awaitingReady = false
                    cueHandler.removeCallbacks(sttReadyWatchdog)
                    AppLogger.w(TAG, "STT start failed before ready — retrying now, not after the watchdog")
                    sttReadyWatchdog.run()
                }
            } }
            // Speech-begin is NOT trusted to cancel the follow-up window: on speakerphone the
            // recognizer hears our own "Listening." cue as speech, which
            // cancelled the timer and let Google close the mic ~3 s later. Only real words
            // (a non-blank partial) count.
            onSpeechBeginCallback = {
                val at = SystemClock.elapsedRealtime()
                cueHandler.post { conv.lastSpeechBeginMs = at; cueHandler.removeCallbacks(continuationTimeoutRunnable) }
            }
            // A refused focus request means a call has the audio.
            onFocusDenied = { result -> cueHandler.post { onFocusRefused(result) } }
            onPartialText = { partial ->
                if (partial.replace(leadingCueEcho(), "").isNotBlank()) cueHandler.post {
                    conv.heardWordsThisUtterance = true
                    talkOverJudge.commit()
                    cueHandler.removeCallbacks(followUpNoSpeechRunnable)
                    cueHandler.removeCallbacks(continuationTimeoutRunnable)
                }
            }
        }
        AudioDiagnostics.start(this)
        SpokenCues.prepare(this)
        cueHandler.postDelayed(periodicDiagUpload, 5_000L)  // no-op unless DiagUploader.enabled
        cueHandler.postDelayed(sessionGuard, 1_000L)
        
        // 5. The server client and the camera mode hooks.
        assistantApi = AssistantApiClient(RetryPolicy(), settingsManager.getApiTimeout())
        CameraMode.onLookTapped = { cueHandler.post { look.onCameraLookTapped() } }
        CameraMode.onWatchFrame = { frame, change -> watchMode.watchFrameOffered(frame, change) }
        lifecycleScope.launch { CameraMode.thermal.collect { watchMode.watchThermalChanged(it) } }
        lifecycleScope.launch { CameraMode.watching.collect { on -> if (!on && cancelUnprompted()) returnToWakeWordListening() } }
        // Camera mode can end by the close button, the back button, the idle timeout or the
        // screen being stopped, not only "stop camera": a close-up asked for by the last answer
        // and a waiting look belong to that session only.
        lifecycleScope.launch {
            CameraMode.active.collect { on ->
                if (!on) {
                    look.nextCrop = null
                    look.lastAnswered = null
                    look.lastAnsweredJpeg = null
                    lookQueue.clear()
                    watchMode.cancel()
                    // A look still out when the camera closed: cancel it and end its turn.
                    if (conv.lookJob?.isActive == true) {
                        conv.lookJob?.cancel(); conv.lookJob = null
                        if (conv.turnInFlight || conv.isVoiceActive) returnToWakeWordListening()
                    }
                }
            }
        }
        assistantApi.onOpenResponsesResponseIdCompleted = { responseId ->
            if (!responseId.isNullOrBlank()) {
                AppLogger.i(TAG, "Persisting OpenResponses response id (voice) for next turn")
                settingsManager.setPreviousResponseId(responseId)
            }
        }
        connectionMonitor = ConnectionMonitor(this)

        // 6. Hooks from messages, calls and timers, and the request headers.
        MessageListener.Hub.onIncoming = { t ->
            cueHandler.post {
                if (MessageMute.chatMuted(this, t)) AppLogger.i(TAG, "Incoming message kept, not announced: its chat is muted")
                textFlow.add(t)
                // Arrived while voice is off: kept for "read my texts", never announced when it is armed later.
                if (voiceModeEnabled) maybeAnnounce() else textFlow.setAside()
            }
        }
        MessageListener.Hub.onRinging = { caller -> cueHandler.post { callVoice.announceCall(caller) } }
        MessageListener.Hub.onClear = { cueHandler.post { textFlow.clear(); AppLogger.i(TAG, "Texts: message history cleared") } }
        AssistantApiClient.extraHeaders = {
            val now = System.currentTimeMillis()
            val v = TimerManager.list(this).joinToString(";") { t ->
                val name = t.name.replace(Regex("[^A-Za-z0-9 ]"), "")
                "$name|${((t.endsAt - now) / 1000).coerceAtLeast(0)}"
            }
            // The bridge attaches its stored [messages] note only in "Always share", so leaving it
            // also stops messages already on the server reaching the assistant.
            // "When I ask" sends 0: its messages ride in the turn's body (LocalInbox), not the store.
            val headers = mutableMapOf("x-share-messages" to if (settingsManager.isShareMessages()) "1" else "0")
            // Alarms and timers not shared: no live list either, not even "none" (QA v0.81 heard the alarm read out).
            if (settingsManager.isShareAlarmsTimers()) headers["x-app-timers"] = v.ifEmpty { "none" }
            // The phone commands switched off, so the server answers those in words instead of
            // tagging the phone to run them (the [[do: ...]] tag passes every
            // switch, so a "pause" with Media off still paused). Absent means none are off.
            PhoneCommand.store(settingsManager.getCommandsOff()).takeIf { it.isNotEmpty() }?.let { headers["x-phone-commands-off"] = it }
            // Reminders through the server's hook: the bridge tells the assistant to run it (lane R).
            if (settingsManager.getReminderDelivery() == app.wakelark.timers.ReminderDelivery.SERVER) headers["x-reminder-delivery"] = "server"
            headers
        }
        // Where this request may look: the Location setting's mode, and a position only when it allows one for these words.
        AssistantApiClient.locationHeaders = { t -> app.wakelark.location.LocationSharer.requestHeaders(settingsManager, t, locationAsk.takeConsent(t)) }
        app.wakelark.location.LocationSharer.start(this, lifecycleScope, settingsManager) { voiceModeEnabled }
        TimerManager.Hub.onFired = { t ->
            // In a call it rings as an ordinary alarm notification: a kitchen timer cannot wait for the call to end.
            if (TimerAnnouncer.handledByVoice(voiceModeEnabled, CallState.inCall(this))) { cueHandler.post { timers.onTimerFired(t) }; true } else false
        }
        TimerManager.Hub.onDismissed = { id -> cueHandler.post { timers.onTimerDismissed(id) } }

        // 7. Recognizer results go to onUtterance (set once).
        sttEngine.onTextResult = { heard ->
            val transcribedText = wordFixes.apply(heard)
            AppLogger.i(TAG, "STT result ready: $transcribedText")
            if (transcribedText != heard) AppLogger.i(TAG, "Word list fixed the words (${heard.length} -> ${transcribedText.length} chars)")
            cueHandler.post { onUtterance(transcribedText) }
        }

        // 8. When TTS finishes: run the waiting hook, or reopen the mic for a follow-up (voice mode on), or stay idle
        ttsEngine.onSpeakingDone = {
            AppLogger.i(TAG, "TTS done")
            // A message counts as announced or read once it has been heard to the end
            // (TextReplyFlow.spoken). Read here, on the TTS thread, and handed to the main
            // thread ahead of the posts below, so a new announcement cannot be confirmed by it.
            val heard = ttsEngine.lastSpeakCompleted == true
            cueHandler.post { textFlow.spoken(heard) }
            tick.stopProcessingTickLoop()
            conv.turnInFlight = false
            // No hook of its own: one parked behind a timer line the user talked over runs now.
            val next = conv.afterSpeaking ?: timers.timerAnnouncer.afterSpeech()
            conv.afterSpeaking = null
            if (next != null) {
                cueHandler.post { if (!timers.announceTimerBefore(next)) next() }
            } else if (voiceModeEnabled) {
                // Reopen the mic for a reply; the end tone now marks the END of the
                // conversation (follow-up window expired), not the end of each reply.
                cueHandler.post {
                    // A line that ended after its conversation did (a late Maps notice, a photo report) must not
                    // open a listening window of its own.
                    if (!LateSpeech.mayReopenMic(conv.isVoiceActive)) {
                        AppLogger.i(TAG, "Speech ended with no conversation open — not reopening the mic")
                        returnToWakeWordListening()
                        return@post
                    }
                    if (!hasHeldReply && conv.replyLog.isNotEmpty()) conv.replyLogDone = true
                    conv.replyAsked = KeepListening.asksQuestion(ttsEngine.lastLine)
                    if (HeldReplyRules.mayAutoResume(hasHeldReply, conv.pausedByUser)) startFollowUpListening()
                    else if (!maybeAnnounce()) startFollowUpListening(afterReply = true)
                }
            } else {
                AppLogger.i(TAG, "TTS done — voice mode is off, staying idle")
                foreground.update(getString(R.string.notification_voice_mode_off))
            }
        }

        // Earbuds or the car dropped mid-reply: keep the rest and stop, do not open the mic over the phone speaker.
        ttsEngine.onOutputLost = {
            AppLogger.i(TAG, "Audio output lost mid-reply — holding the rest and ending the conversation")
            held.holdReply()
            if (hasHeldReply) interruptions.interrupted(Interruptions.Reason.HEADSET_DROP, SystemClock.elapsedRealtime())
            if (conv.isVoiceActive) endConversation() else returnToWakeWordListening()
        }
        // The call link dropped while the headset stayed connected (both earbuds taken out): pause, do not
        // carry on through the phone. True tells ConversationAudio not to claim the link back.
        ConversationAudio.onHeadsetLost = lost@{
            val tts = ttsEngine
            if (ttsEngine.state.value !is AndroidTtsEngine.State.Speaking) return@lost false
            AppLogger.i(TAG, "Headset call link lost mid-reply — pausing")
            tts.outputGone("headset link lost")
            true
        }
        // A reply held for a dropped headset or car goes on when one comes back within a minute.
        // The one call guard sits at the TTS layer: every spoken path passes AndroidTtsEngine.speak or
        // speakQueued, so one check there covers announcements, replies, timers and local lines without
        // a check at each call site. While a call is live nothing is spoken; the service holds what was
        // blocked and offers it again after the call.
        ttsEngine.callGuard = { CallState.inCall(this) }
        ttsEngine.onBlockedByCall = { text, queued ->
            if (queued) blockedByCall += text
            cueHandler.post {
                AppLogger.i(TAG, "A call is live — speech held (${text.length} chars)")
                if (conv.isVoiceActive) callHold.abortForCall("speech blocked during a call")
            }
        }

        // 9. Collectors that mirror the link, the speech engine and the headphones into the conversation and the notification.
        lifecycleScope.launch {
            connectionMonitor.state.collect { state ->
                onLinkState(state)
                if (state is ConnectionMonitor.ConnectionState.Connected) sendHeldIfReady()
                foreground.updateForConnection(state)
            }
        }

        lifecycleScope.launch {
            ttsEngine.state.collect { state ->
                when (state) {
                    is AndroidTtsEngine.State.Speaking -> {
                        VoiceSessionState.setSpeaking()
                        // The first spoken word ends the thinking tick (CUE-5). Here, not where the
                        // sentences are queued: this is when the voice actually starts.
                        tick.stopProcessingTickLoop()
                    }
                    is AndroidTtsEngine.State.Ready -> tick.resumeTickAfterFiller()
                    is AndroidTtsEngine.State.Error -> {
                        VoiceSessionState.setError(state.msg)
                        // The rest of a reply must not go on being queued into a failed engine.
                        conv.streamingJob?.cancel()
                        // A speak() the engine refused: start the client again, and tell the user the turn failed (H4).
                        val rebound = ttsEngine.rebindIfNeeded() == true
                        // Belt-and-suspenders: force wake word re-arm even if onSpeakingDone
                        // was never called (e.g., third-party TTS engine with different contract)
                        if (voiceModeEnabled) {
                            if (rebound && conv.isVoiceActive) endWithErrorTone("the speech engine refused to speak") else returnToWakeWordListening()
                        }
                    }
                    else -> {}
                }
            }
        }

        // Observe headphone state and update notification label
        lifecycleScope.launch {
            headphoneDetector.stateFlow().collect { state ->
                val route = when (state) {
                    is HeadphoneDetector.HeadphoneState.Wired -> getString(R.string.notification_route_headphones)
                    is HeadphoneDetector.HeadphoneState.Bluetooth -> getString(R.string.notification_route_headphones)
                    else -> getString(R.string.notification_route_speaker)
                }
                foreground.audioRoute = route
                foreground.update(foreground.lastStatus)
            }
        }

        // 10. The charger receiver: the wake lock is released while charging.
        powerConnectionReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_POWER_CONNECTED -> {
                        AppLogger.d(TAG, "Power connected — releasing WakeLock")
                        powerHolds.releaseWakeLock()
                        powerHolds.updateScreenHold("charger connected", charging = true)
                    }
                    Intent.ACTION_POWER_DISCONNECTED -> {
                        AppLogger.d(TAG, "Power disconnected — re-acquiring WakeLock")
                        // Re-acquire only if service is still running (screen may be off)
                        if (!powerHolds.isWakeLockHeld()) {
                            powerHolds.acquireWakeLock()
                        }
                        powerHolds.updateScreenHold("charger removed", charging = false)
                    }
                }
            }
        }
        val powerFilter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        if (powerConnectionReceiver != null && !powerReceiverRegistered) {
            registerReceiver(powerConnectionReceiver, powerFilter)
            powerReceiverRegistered = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)

        if (intent?.action != ACTION_STOP) {
            foreground.ensureStarted()
        }
        // A service recreated by a plain action (the app's re-arm on resume, a voice-mode
        // toggle) used to skip loading the engines, so the wake listener stayed off
        // and every "hey isaac" went unheard.
        var loadedNow = false
        if (!enginesStarted && intent?.action != ACTION_STOP && intent?.action != ACTION_VOICE_BUTTON) {
            loadedNow = true
            AppLogger.w(TAG, "Service started by ${intent?.action ?: "a restart"} with no engines — loading them")
            powerHolds.acquireWakeLock()
            loadAndStartEngines()
            if (intent?.action == ACTION_REARM_WAKE_WORD) return START_STICKY
        }

        when (intent?.action) {
            ACTION_STOP -> {
                AppLogger.i(TAG, "Stop requested (notification or app)")
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE_MANUAL_MIC -> {
                pauseForManualMic()
                return START_STICKY
            }
            ACTION_RESUME_MANUAL_MIC -> {
                resumeAfterManualMic()
                return START_STICKY
            }
            ACTION_VOICE_MODE_CHANGED -> {
                val on = intent.getBooleanExtra(EXTRA_VOICE_MODE_ENABLED, true)
                AppLogger.i(TAG, "Voice mode changed: voiceModeEnabled=$on")
                if (on) sleepRunner.sleepTimerRestart("armed")  // arming starts the Sleep timer's count
                applyVoiceMode(on, "voice mode changed")
                if (on) warmServer(WarmCall.Reason.VOICE_MODE)
                return START_STICKY
            }
            ACTION_REFRESH_SETTINGS -> {
                refreshFromSettings()
                return START_STICKY
            }
            ACTION_VOICE_BUTTON -> {
                onVoiceButton(intent.getStringExtra(EXTRA_BUTTON_SOURCE) ?: "button")
                return START_STICKY
            }
            ACTION_TYPED_TURN -> {
                onTypedTurn(intent.getStringExtra(EXTRA_TYPED_TEXT).orEmpty())
                return START_STICKY
            }
            ACTION_TEST_DIRECTIVE -> {
                intent.getStringExtra(EXTRA_TYPED_TEXT)?.takeIf { it.isNotBlank() }?.let { runPhoneDirective(it) }
                return START_STICKY
            }
            ACTION_TEST_SAY -> {
                intent.getStringExtra(EXTRA_TYPED_TEXT)?.takeIf { it.isNotBlank() }?.let { conv.afterSpeaking = { endConversation() }; speakLocal(it) }
                return START_STICKY
            }
            ACTION_CALIBRATE_WAKE -> {
                runWakeCalibration(null)
                return START_STICKY
            }
            ACTION_REARM_WAKE_WORD -> {
                AppLogger.i(TAG, "Re-arming wake word (app returned from background)")
                if (voiceModeEnabled && !manualMicOverride && !conv.isVoiceActive) {
                    startWakeWordListening()
                } else {
                    AppLogger.d(TAG, "Rearm requested but conditions not met: voiceModeEnabled=$voiceModeEnabled manualMicOverride=$manualMicOverride isVoiceActive=${conv.isVoiceActive}")
                }
                return START_STICKY
            }
            else -> {
                if (!loadedNow) {
                    powerHolds.acquireWakeLock()
                    loadAndStartEngines()
                }
                return START_STICKY
            }
        }
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    // ===== Engines and wake word =====

    private fun loadAndStartEngines() {
        if (enginesStarted) {
            AppLogger.d(TAG, "loadAndStartEngines() skipped — engines already started")
            syncVoiceModeState()
            return
        }
        enginesStarted = true
        connectionMonitor.start()

        // TTS — init immediately (internally async via callback)
        ttsEngine.init()

        // STT — observe state changes
        lifecycleScope.launch {
            sttEngine.state.collect { state ->
                when (state) {
                    is AndroidSttEngine.State.Ready -> {
                        AppLogger.d(TAG, "STT engine ready")
                        if (!conv.isVoiceActive) {
                            foreground.update(getString(R.string.notification_wake_armed))
                        }
                    }
                    is AndroidSttEngine.State.Listening -> {
                        AppLogger.d(TAG, "STT engine listening")
                        conv.wakeToSttTransitionInFlight = false
                        sttFallbackTimeoutRunnable?.let { cueHandler.removeCallbacks(it) }
                        sttFallbackTimeoutRunnable = null
                        foreground.update(getString(R.string.notification_listening))
                        // setListening() moved to onSttReady(): this fires before the mic is ready.
                    }
                    is AndroidSttEngine.State.Error -> {
                        conv.wakeToSttTransitionInFlight = false
                        AppLogger.e(TAG, "STT error: ${state.msg}")
                        foreground.update(getString(R.string.notification_stt_error))
                        VoiceSessionState.setError(state.msg)
                    }
                    else -> {}
                }
            }
        }
        sttEngine.init()

        // Wake word engine — ONNX model loading is HEAVY (1-3s) and MUST run
        // off the main thread to prevent ANR during app startup or service bind.
        // loadAndStartEngines() is called from onStartCommand() (main thread), so
        // we defer the entire wake word + start sequence to a background coroutine.
        lifecycleScope.launch(Dispatchers.Main) {
            foreground.update(getString(R.string.notification_loading))
            withContext(Dispatchers.IO) {
                val setup = wakeSetup()
                wakeWordEngine = createWakeEngine(setup)
                lastWakeSetup = setup
            }
            // Start listening for wake word — only if voice mode is enabled
            if (voiceModeEnabled) {
                startWakeWordListening()
            } else {
                AppLogger.i(TAG, "Voice mode disabled — skipping wake word start")
                foreground.update(getString(R.string.notification_voice_mode_off))
            }
            // The first car-button press of the day used to be dropped here.
            if (conv.pendingVoiceButton) { conv.pendingVoiceButton = false; onVoiceButton("queued press") }
            runQueuedTyped()
        }
    }

    /** The wake settings as saved now, with the engine they pick (WakeListenerSetup). */
    private fun wakeSetup(): WakeListenerSetup = WakeListenerSetup.of(
        model = settingsManager.getWakeWordModel(),
        phrase = settingsManager.getWakePhrase(),
        sensitivity = settingsManager.getWakeWordSensitivity(),
        onDeviceSwitch = settingsManager.isWakeOnDevice(),
        filter = WakeFilterPolicy.resolve(currentDevice().filter, AudioRouteProbe.current(this)),
        assistantName = settingsManager.getAssistantName(),
    ) { phrase, name -> KwsWakeWordEngine.supports(this, phrase, name) }

    /** On-device keyword spotting unless it is switched off or cannot spot this phrase. */
    private fun createWakeEngine(setup: WakeListenerSetup): WakeWordEngine {
        AppLogger.i(TAG, "Wake listener: ${if (setup.onDevice) "on-device keyword model" else "Google speech recognition"}")
        return if (setup.onDevice) {
            KwsWakeWordEngine.gains.load(settingsManager.getWakeProfiles())
            val dev = currentDevice()
            KwsWakeWordEngine(this, setup.sensitivity, setup.phrase, setup.assistantName).apply {
                setMicGain(dev.micGain); cleanup = setup.filter
                filterAuto = WakeFilterPolicy.noiseMayAdd(dev.filter)
                // The assistant saying the wake phrase is not the user (SelfWakeGuard).
                ttsEngine.let { t -> t.wakePhrase = { settingsManager.getWakePhrase() }; selfWake = { now -> t.selfWake.blocks(now) } }
                // The recorder waits for the Bluetooth link before it moves to the device mic, and a silent device mic is saved on the row.
                linkUp = { app.wakelark.audio.ScoLink.up(ConversationAudio.holding && ConversationAudio.linkReady(this@VoiceService)) }
                onMicSilent = { cueHandler.post { app.wakelark.settings.DeviceStore.save(settingsManager); if (ConversationAudio.lingering) ConversationAudio.release(this@VoiceService, why = "the device mic was silent") } }
            }
        } else {
            SpeechRecognizerWakeEngine(this, setup.phrase, setup.sensitivity).apply { setMicGain(currentDevice().micGain) }
        }
    }

    private var lastFilterLine = ""

    /** The device record in force now: the connected device with a mic, else Phone alone. Its gain and filter replaced two global settings. */
    private fun currentDevice(): app.wakelark.wakeword.DeviceBook.Device = app.wakelark.settings.DeviceStore.current(this, settingsManager)

    /** The device log: written whenever audio devices connect or leave. */
    private val deviceTracker by lazy { DeviceTracker(this, settingsManager) }

    /**
     * The road-noise filter follows the mode and the audio route (Auto: on for a car or
     * Bluetooth hands-free). Applied to the running listener without a rebuild; the running
     * setup is updated to match so the next settings refresh does not rebuild for it.
     */
    private fun applyFilterPolicy() {
        if (!::wakeWordEngine.isInitialized) return
        val mode = currentDevice().filter
        val route = AudioRouteProbe.current(this)
        val on = WakeFilterPolicy.resolve(mode, route)
        (wakeWordEngine as? KwsWakeWordEngine)?.let { it.cleanup = on; it.filterAuto = WakeFilterPolicy.noiseMayAdd(mode); it.rereadRoute() }
        lastWakeSetup = lastWakeSetup?.copy(filter = on)
        val line = WakeFilterPolicy.logLine(mode, route, on)
        if (line != lastFilterLine) { lastFilterLine = line; AppLogger.i(TAG, line) }
    }

    private fun startWakeWordListening() {
        if (!::wakeWordEngine.isInitialized) {
            AppLogger.i(TAG, "Wake word start requested before engine init completed — deferring")
            return
        }
        if (manualMicOverride) {
            AppLogger.d(TAG, "Skipping wake word start because manual mic override is active")
            return
        }
        if (CallState.inCall(this)) {
            // Listening is held during a call; checkWakeListener starts it again once the call is over.
            AppLogger.i(TAG, "Wake listener not started: a call is live")
            return
        }
        foreground.update(getString(R.string.notification_wake_armed))
        idleLink.holdLinkForIdleWake()
        try {
            AppLogger.d(TAG, "Starting wake word listener...")
            (wakeWordEngine as? KwsWakeWordEngine)?.apply {
                extraKeywords = { if (StopwatchManager.state(this@VoiceService).running) KwsWakeWordEngine.LAP_KEYWORDS else "" }
                onKeyword = { kw -> if (kw == "lap") onLapKeyword() }
                // Idle: no talk-over to judge, so no "stop" in the streams (KwsWakeWordEngine.STOP_KEYWORDS).
                onBurst = null
                onSpeech = null
            }
            wakeWordEngine.startListening(
                onWakeWordDetected = { onWakeWordDetected() },
                onError = { err ->
                    AppLogger.e(TAG, "Wake word error: $err")
                    foreground.update(getString(R.string.notification_wake_error))
                    // The loop is dead: try again after 2, 5, 15, then 30 s.
                    cueHandler.removeCallbacks(wakeRearmRunnable)
                    cueHandler.postDelayed(wakeRearmRunnable, wakeRearm.delayAfterError())
                }
            )
            if (wakeCalibration.pending) wakeCalibration.onIdleArm()
        } catch (e: Exception) {
            AppLogger.e(TAG, "Wake word start exception", e)
            foreground.update(getString(R.string.notification_wake_error))
        }
    }

    /**
     * "next lap" heard by the wake listener while the stopwatch runs: the lap is stamped
     * now, a tone confirms it, and the listener stays armed for the next one. Through
     * "hey isaac, lap" the lap landed 5-10 s late (wake, listening cue, recognizer final).
     */
    private fun onLapKeyword() {
        if (conv.isVoiceActive) return
        val reply = StopwatchManager.run(this, StopwatchCommand.LAP)
        chatHistoryManager.appendUserMessage("next lap")
        chatHistoryManager.appendAssistantMessage(reply)
        // A short click: the listening tone here sounded like the mic opening (t177).
        cuePlayer.play(R.raw.lap_click, 1.0f, "tone(lap)")
    }

    /**
     * "Missed wake" (notification action or main screen): file the last 12 s the wake listener
     * heard as kind "missed". Only a wake that works sends a clip by itself, so without
     * this the misses are never recorded. A chirp
     * confirms an upload and the cancel tone a refusal, since the press is often made from
     * the shade with the screen off and nothing else would say whether it took.
     */
    private fun onWakeWordDetected() {
        AppLogger.i(TAG, "onWakeWordDetected() callback reached — isVoiceActive=${conv.isVoiceActive} manualMicOverride=$manualMicOverride")
        // Guard: if TTS is currently playing, ignore wake word to prevent interference
        if (conv.isVoiceActive) {
            when (WakeDuringVoice.decide(true, conv.bargeInArmed, bargeIn.isThinking())) {
                WakeDuringVoice.DROP_REQUEST_AND_LISTEN -> { conv.typedTurn = false; bargeIn.onWakeWhileThinking(); return }
                WakeDuringVoice.CUT_IN_SPEECH -> { conv.typedTurn = false; talkOver.onBargeIn("wake phrase heard"); return }
                WakeDuringVoice.IGNORE -> Unit
            }
            AppLogger.d(TAG, "Wake word detected during voice activity — ignored (isVoiceActive=true)")
            return
        }
        if (conv.wakeToSttTransitionInFlight) {
            AppLogger.d(TAG, "Wake word detected while wake->STT transition already in flight — ignored")
            return
        }
        if (CallState.inCall(this)) {
            // Most likely the call itself said it; taking the headset would pull the call audio.
            AppLogger.i(TAG, "Wake word ignored: phone call in progress")
            return
        }
        // NOTE: manualMicOverride guard REMOVED — the wake word engine is already stopped
        // by pauseForManualMic(), so this guard was redundant AND caused bugs when the flag
        // got stuck (blocking wake word permanently). A 30s safety timer auto-resets the flag.

        AppLogger.i(TAG, "Wake word DETECTED — transitioning to listening state")
        sleepRunner.sleepTimerRestart("wake")
        // Log what else is playing and where sound goes, for when the cues cannot be heard.
        // Posted, so the device query adds nothing to the wake-to-listen path.
        cueHandler.post { try { AppLogger.i(TAG, "Audio at wake: " + app.wakelark.diag.AudioDiagnostics.snapshot(getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager) + " voiceLink=" + ConversationAudio.holding) } catch (_: Exception) {} }
        // The assistant process starts while the user is still speaking (one call a minute at most).
        warmServer(WarmCall.Reason.WAKE)
        errorStreak.reset()
        conv.questionMisses = 0
        conv.blankSpeechMisses = 0
        // Cancel any in-flight SSE stream from previous wake-word session
        conv.streamingJob?.cancel()
        conv.streamingJob = null
        tick.stopProcessingTickLoop()

        // Cue is deferred to onSttReady(); taking the headset mic now lets the SCO link
        // come up during the 850 ms handoff gap instead of after the recognizer starts.
        conv.pendingListenCue = settingsManager.getWakeSound()
        // The first listen after the wake word gets the same hard reply window as a
        // follow-up, with silent re-listens. Google returned a blank 3 s after "Listening"
        // while the user was starting to talk and "Didn't catch that"
        // cut them off; now only the full window of silence ends it, with "Stopped listening".
        conv.inFollowUp = true
        conv.firstAfterWake = true
        conv.followUpDeadline = 0L
        conv.turnInFlight = false
        ConversationAudio.acquire(this)
        // The Google wake recognizer tears down the shared speech service, so after it the first start
        // hits error 11 ("speech service disconnected"). Rebuild up front, while the headset link comes
        // up (~1 s), so the recognizer has bound by the time it starts. The on-device listener leaves the
        // service alone; rebuilding anyway makes every start race a fresh, unbound recognizer (error 11,
        // ~0.8 s lost to the retry). Real errors still set needsReload.
        if (wakeWordEngine !is KwsWakeWordEngine) sttEngine.needsReload = true
        conv.isVoiceActive = true
        conv.wakeToSttTransitionInFlight = true
        // Screen state flips to Listening in onSttReady(), together with the spoken cue.
        AppLogger.i(TAG, "Wake handled — waiting for the recognizer; screen flips to Listening in onSttReady")
        foreground.update(getString(R.string.notification_wake_heard))

        try {
            // SpeechRecognizerWakeEngine already stops itself before invoking onWakeWordDetected().
            // Stopping it again here causes extra cancel churn in Samsung's recognition service.
            // The on-device listener has already released the mic (it joins on stop). The
            // fixed 850 ms gap dated from the Google wake recognizer; now the start waits only
            // for the headset link, checked every 100 ms.
            val gap = if (wakeWordEngine is KwsWakeWordEngine) 100L else 850L
            AppLogger.d(TAG, "Wake word already stopped — checking the headset link from ${gap}ms")
            cueHandler.removeCallbacks(sttStartRunnable)
            cueHandler.removeCallbacks(startWhenLinkReady)
            linkWaitStartedAt = SystemClock.elapsedRealtime()
            cueHandler.postDelayed(startWhenLinkReady, gap)

            // Fallback timeout: if STT doesn't confirm Listening state within
            // silenceTimeout + 5s, force a return to wake word listening.
            // This is the recovery path when startListening() returns early
            // due to recognizer not being ready yet.
            val runnable = Runnable {
                conv.wakeToSttTransitionInFlight = false
                AppLogger.w(TAG, "STT fallback timeout — recognizer never confirmed Listening state")
                returnToWakeWordListening()
            }
            sttFallbackTimeoutRunnable = runnable
            cueHandler.postDelayed(
                runnable,
                settingsManager.getSilenceTimeout() * 1000L + 5000L
            )
        } catch (e: Exception) {
            AppLogger.e(TAG, "Error in wake word → STT transition", e)
        }
    }

    // ===== Sending a turn to the server =====

    /** The chat line for a sent turn: the text plus '[photo]' or '[N photos]'. */
    private fun photoLabel(text: String, photos: Int) =
        if (photos == 0) text else "$text [${if (photos == 1) "photo" else "$photos photos"}]".trim()

    /**
     * One server turn, in this order:
     *  1. Guards: a queued directive chain ends here. Blank text with no photo, or no server address, ends the turn.
     *  2. Build the request: the phone data payload, a held offline turn resent with its own id, the pending photos,
     *     and whether the reply is spoken or only shown (a typed turn with voice mode off).
     *  3. Open the stream: the user line in the chat, the processing state, the thinking tick and the
     *     "Still working" timer, then streamResponse. The timers, sharing, commands-off and location headers come
     *     from AssistantApiClient.extraHeaders and locationHeaders, set in onCreate. The wake phrase is then armed.
     *  4. Speak sentences as they arrive. Each chunk is scanned for a do-directive tag. The first one stops speech,
     *     and the reply's commands run at its end or after DIRECTIVE_COLLECT_MS. Otherwise sentences pass the
     *     lead-in gate to the voice, or go into the held reply after a talk-over.
     *  5. Done: the reply goes to the chat with its audio cards, trailing sentences are spoken, and its directives
     *     are queued, or dropped when the turn came from a directive (phone data keeps one hop).
     *  6. End the turn: mark the stream complete, speak the whole reply if nothing was spoken yet, show it only
     *     for a typed turn, or go back to the wake word.
     *  7. Error: a cancelled stream is ignored. Otherwise the failure is shown, the turn may be held until the
     *     server is back, and a line that fits the kind of failure is spoken, or the error tone after repeated failures.
     */
    private fun sendToAssistantAndSpeak(text: String) {
        // A queued command that went to the assistant ends the queue: its reply's own commands are dropped (nested), and
        // the commands after it were written before that answer.
        if (conv.turnFromDirective) directiveQueue.drop().takeIf { it > 0 }?.let { AppLogger.i(TAG, "Phone directive went to the assistant: $it queued after it dropped") }
        // Guard: skip empty text (e.g., STT timeout returned empty string); a photo on its own is a message
        if (text.isBlank() && app.wakelark.util.PendingAttachments.count.value == 0) {
            AppLogger.w(TAG, "STT returned blank — returning to wake word")
            returnToWakeWordListening()
            return
        }

        val baseUrl = settingsManager.getServerUrl()
        val token = settingsManager.getApiToken()
        if (baseUrl.isBlank()) {
            AppLogger.w(TAG, "API call aborted: endpoint not configured")
            conv.afterSpeaking = { endConversation() }
            sayLocal("The server address is not set. Add it in Settings.")
            return
        }

        val phoneData = phoneDataPayload
        phoneDataPayload = null
        phoneDataTurn = phoneData != null
        val resend = conv.resendHeld
        conv.resendHeld = null
        val turnId = resend?.id ?: java.util.UUID.randomUUID().toString()
        AppLogger.i(TAG, "Sending query to the assistant: $text")
        // Memory per turn, so a climb toward running out of heap shows in the log.
        Runtime.getRuntime().let { r -> AppLogger.i(TAG, "heap ${(r.totalMemory() - r.freeMemory()) shr 20} MB used of ${r.maxMemory() shr 20} MB") }
        val photos = if (resend != null) emptyList() else app.wakelark.util.PendingAttachments.take()
        val images = resend?.photos ?: photos.map { it.jpeg }
        val sentAtMs = SystemClock.elapsedRealtime()
        // A typed turn with voice mode off is shown, not spoken, and gets no spoken status cues.
        val typed = conv.typedTurn
        val speaks = TypedTurn.speaks(typed, voiceModeEnabled)
        conv.streamingJob = lifecycleScope.launch {
            // A held turn is already in the chat from when it was first sent.
            if (resend == null && phoneData == null) withContext(Dispatchers.IO) {
                chatHistoryManager.appendUserMessage(photoLabel(text, photos.size),
                    photos.map { app.wakelark.util.PendingAttachments.keep(this@VoiceService, it) }.filter { it.isNotEmpty() })
            }
            // A held turn that expired is said once, ahead of this reply.
            if (conv.expiredUnsaid) {
                conv.expiredUnsaid = false
                if (speaks) ttsEngine.speakQueued(OfflineTurn.EXPIRED_LINE)
            }
            VoiceSessionState.setProcessing()
            foreground.update(app.wakelark.ui.AssistantNameUi.named(this@VoiceService, R.string.notification_processing))
            assistantApi.setTimeout(settingsManager.getApiTimeout())
            conv.replyChunkSeen = false
            // The thinking tick starts as soon as the "heard you" tone has finished and runs until the
            // first spoken word; "Still working on it." is said once at 6 s.
            conv.fillerSaid = false
            conv.fillerTickPending = false
            tick.stopProcessingTickLoop()
            if (speaks) tick.startProcessingTickLoop(SlowReplyCue.firstTickDelayMs(conv.thinkingCueEndsAt - SystemClock.elapsedRealtime()))
            cueHandler.postDelayed(tick.stillWorkingRunnable, SlowReplyCue.STILL_WORKING_MS)
            assistantApi.streamResponse(
                baseUrl = baseUrl,
                token = token,
                text = text,
                openResponsesUser = settingsManager.getOrCreateOpenResponsesUser(),
                previousResponseId = settingsManager.getPreviousResponseIdOrNull(),
                appMode = if (speaks) "voice" else null,
                images = images,
                turnId = turnId,
                phoneData = phoneData
            )
            // The wake phrase now works while the request is out (BRG-1).
            bargeIn.armWakeWhileThinking()
            // The tick is started above, from the end of the "heard you" tone, and stopped by the first
            // spoken word (the TTS state collector in onCreate). It used to start only after the first
            // chunk, when speech was already under way, so the wait before it was silence.

            val coordinator = StreamingSpeechCoordinator()
            conv.replyLog.clear()
            conv.replyLogDone = false
            val directives = mutableListOf<String>()
            fun speakable(sentence: String): String {
                PHONE_DIRECTIVE.findAll(sentence).filterNot { app.wakelark.state.StateDirective.isRefresh(it.groupValues[1]) }.forEach { directives += it.groupValues[1].trim() }
                return app.wakelark.ui.ModelTag.strip(app.wakelark.ui.AudioTag.strip(sentence.replace(PHONE_DIRECTIVE, ""))).trim()
            }
            var firstChunkSeen = false
            var spokenCount = 0
            // Act first: a [[do: ...]] runs the moment it is parsed, and a lead-in
            // of a few words before it is never spoken (LeadInGate).
            val raw = StringBuilder()
            // Where the next directive scan starts: text before it holds no open "[[" (S382).
            var scanFrom = 0
            var partialShownAtMs = 0L
            val gate = LeadInGate()
            var directiveRan = false
            var collected: List<String> = emptyList()
            var collectFired = false
            var collectJob: kotlinx.coroutines.Job? = null
            fun replyDirectives(text: CharSequence) = PHONE_DIRECTIVE.findAll(text).map { it.groupValues[1].trim() }
                .filterNot { app.wakelark.state.StateDirective.isRefresh(it) }.toList()
            // Runs the reply's commands: the first now, the rest queued behind it. Once, from the end of the reply or the timer.
            fun fireDirectives() {
                if (collectFired) return
                collectFired = true
                // Barge-in or a newer turn ended this reply while it was being read: its commands are not run.
                if (collectJob?.isActive == false) return
                AppLogger.i(TAG, "Phone directive acted on while the reply streams (${collected.size} in the reply)")
                assistantApi.cancelStream()
                conv.turnInFlight = false
                conv.afterSpeaking = null
                directiveQueue.start(collected)?.let { runPhoneDirective(it) }
                collectJob?.cancel()
            }
            fun speakOut(sentence: String) {
                if (sentence.isEmpty() || !speaks) return
                if (ttsWouldSpeak(sentence)) conv.replyLog += sentence
                ttsEngine.speakQueued(sentence)
            }
            val leadInRelease = Runnable {
                if (conv.streamingJob?.isActive != true || conv.replyHeld) return@Runnable
                gate.release().forEach { speakOut(it) }
            }
            assistantApi.events.collect { event ->
                when (event) {
                    is AssistantApiClient.ApiEvent.Chunk -> {
                        raw.append(event.text)
                        // A tag already seen: the rest of the reply is read only for more tags, for at most COLLECT_MS.
                        if (directiveRan) { if (!collectFired) collected = replyDirectives(raw); return@collect }
                        if (!conv.replyHeld && !conv.turnFromDirective) {
                            val tail = raw.substring(scanFrom)
                            PHONE_DIRECTIVE.findAll(tail).firstOrNull { !app.wakelark.state.StateDirective.isRefresh(it.groupValues[1]) }?.let { _ ->
                                directiveRan = true
                                // The server answered: the failure streak (END-6) is over.
                                errorStreak.reset()
                                gate.drop()
                                cueHandler.removeCallbacks(leadInRelease)
                                tick.stopProcessingTickLoop()
                                collectJob = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
                                collected = replyDirectives(raw)
                                // "[[do: A]]\n[[do: B]]": B may still be on its way. Act at the end of the reply, or after COLLECT_MS.
                                cueHandler.postDelayed({ fireDirectives() }, DIRECTIVE_COLLECT_MS)
                                return@collect
                            }
                            // No directive yet: resume at the first still-open "[[", or the last char (a "[[" split across chunks).
                            val closedTo = tail.lastIndexOf("]]").let { if (it < 0) 0 else it + 2 }
                            val open = tail.indexOf("[[", closedTo)
                            scanFrom += if (open >= 0) open else maxOf(closedTo, tail.length - 1)
                        }
                        // A typed turn's reply shows in the chat as it arrives, refreshed about every 100 ms.
                        if (typed) {
                            val nowMs = SystemClock.elapsedRealtime()
                            if (nowMs - partialShownAtMs >= 100L) {
                                partialShownAtMs = nowMs
                                VoiceSessionState.setPartialReply(replyShown(raw.toString()))
                            }
                        }
                        if (!firstChunkSeen) {
                            firstChunkSeen = true
                            conv.replyChunkSeen = true
                            logFirstTextLatency(SystemClock.elapsedRealtime() - sentAtMs)
                            // The server answered: the failure streak (END-6) is over.
                            errorStreak.reset()
                        }
                        val sentences = coordinator.onChunk(event.text)
                        if (conv.replyHeld) {
                            (gate.release() + sentences.map { speakable(it) }).filter { ttsWouldSpeak(it) }.let { conv.heldReply += it; conv.replyLog += it }
                            return@collect
                        }
                        if (sentences.isNotEmpty()) {
                            if (spokenCount == 0 && speaks) bargeIn.armBargeIn(talkOver = true)
                            spokenCount += sentences.size
                            val out = gate.offer(sentences.map { speakable(it) }.filter { it.isNotEmpty() })
                            cueHandler.removeCallbacks(leadInRelease)
                            out.forEach { speakOut(it) }
                            if (gate.hasHeld) cueHandler.postDelayed(leadInRelease, LeadInGate.HOLD_MS)
                        }
                    }
                    is AssistantApiClient.ApiEvent.Done -> {
                        tick.stopProcessingTickLoop()
                        app.wakelark.testmark.TestMarkNotifier.onReply(applicationContext, event.fullText)
                        cueHandler.removeCallbacks(leadInRelease)
                        if (directiveRan) { if (!collectFired) { collected = replyDirectives(event.fullText); fireDirectives() }; return@collect }
                        if (conv.replyHeld) {
                            (gate.release() + coordinator.onDone(event.fullText).map { speakable(it) }).filter { ttsWouldSpeak(it) }.let { conv.heldReply += it; conv.replyLog += it }
                            conv.heldStreamDone = true
                            withContext(Dispatchers.IO) {
                                chatHistoryManager.appendAssistantMessage(replyShown(event.fullText))
                                addAudioCards(event.fullText)
                            }
                            AppLogger.i(TAG, "Reply finished while held: ${conv.heldReply.size} sentences kept")
                            conv.streamingJob?.cancel()
                            return@collect
                        }
                        if (event.fullText.isNotBlank()) {
                            AppLogger.i(TAG, "Assistant response complete, starting TTS")
                            withContext(Dispatchers.IO) {
                                chatHistoryManager.appendAssistantMessage(replyShown(event.fullText))
                                addAudioCards(event.fullText)
                            }
                            VoiceSessionState.clearPartialReply()
                            if (speaks) bargeIn.armBargeIn(talkOver = true)
                            if (speaks) VoiceSessionState.setSpeaking()
                            if (speaks) foreground.update(app.wakelark.ui.AssistantNameUi.named(this@VoiceService, R.string.notification_speaking))

                            // Feed fullText to coordinator so it can flush any text that arrived
                            // via Done but wasn't captured in individual Chunk events.
                            val trailing = coordinator.onDone(event.fullText)
                            // A lead-in still held is part of the reply now: it goes first.
                            gate.release().forEach { speakOut(it) }
                            if (trailing.isNotEmpty()) {
                                for (rawSentence in trailing) speakOut(speakable(rawSentence))
                            }

                            spokenCount += trailing.size
                            // Safety net ONLY when nothing was spoken at all. It used to fire whenever
                            // the trailing flush was empty, which is the normal case, and its
                            // QUEUE_FLUSH restarted the reply from the top (the echo bug).
                            // [[do: refresh phone state]] only sends the state again (state/PhoneStateSync); it is not a command to run or a turn to start.
                            if (PHONE_DIRECTIVE.findAll(event.fullText).any { app.wakelark.state.StateDirective.isRefresh(it.groupValues[1]) }) {
                                app.wakelark.state.PhoneStateSync.refresh()
                                AppLogger.i(DirectiveResult.TAG, DirectiveResult.line("refresh_state", true, ""))
                            }
                            replyDirectives(event.fullText).forEach { if (it !in directives) directives += it }
                            // A phone-data reply keeps its other commands (only a second `get` is dropped); any other reply to a directive keeps none.
                            val oneHop = phoneDataTurn
                            if (oneHop) {
                                val (kept, ignored) = app.wakelark.commands.PhoneData.afterOneHop(directives)
                                if (ignored > 0) {
                                    AppLogger.w(TAG, app.wakelark.commands.PhoneData.IGNORED_LOG)
                                    directives.clear(); directives += kept
                                }
                                phoneDataTurn = false
                            }
                            if (conv.turnFromDirective && !oneHop && directives.isNotEmpty()) {
                                AppLogger.w(TAG, "Phone directive in a reply to a directive — dropped (${directives.size})")
                                directives.forEach { _ -> AppLogger.i(DirectiveResult.TAG, DirectiveResult.line("nested", false, "")) }
                                directives.clear()
                            }
                            conv.turnFromDirective = false
                            directiveQueue.start(directives)?.let { d -> conv.afterSpeaking = { runPhoneDirective(d) } }
                            val spokenText = replyShown(event.fullText)
                            if (spokenCount == 0 && spokenText.isEmpty() && directives.isNotEmpty()) {
                                conv.turnInFlight = false
                                conv.afterSpeaking = null
                                runPhoneDirective(directives.first())
                            } else if (spokenCount == 0 && spokenText.isEmpty()) {
                                returnToWakeWordListening()  // the reply was only [[do: refresh phone state]]
                            } else if (!speaks) {
                                speakSilently(spokenText)  // shown, not spoken: the turn ends here
                            } else if (spokenCount == 0) {
                                ttsEngine.speak(spokenText)
                            } else {
                                ttsEngine.markStreamComplete()
                            }
                            DiagUploader.upload(baseUrl, "turn-done")
                        } else {
                            AppLogger.w(TAG, "Assistant returned empty response")
                            returnToWakeWordListening()
                        }
                        conv.streamingJob?.cancel()
                    }
                    is AssistantApiClient.ApiEvent.Error -> {
                        // A cancelled stream (superseded by a newer turn, or the service stopping)
                        // must not touch the turn now running: the event flow is shared.
                        if (event.kind == app.wakelark.api.ApiErrorKind.CANCELLED) {
                            AppLogger.i(TAG, "API error ignored: cancelled (${event.message})")
                            return@collect
                        }
                        // A tag already arrived: the reply is cut short, but the commands it brought still run.
                        if (directiveRan) { AppLogger.w(TAG, "API error after a phone directive: ${event.message}"); fireDirectives(); return@collect }
                        conv.turnInFlight = false
                        AppLogger.e(TAG, "API error: ${event.message}")
                        tick.stopProcessingTickLoop()
                        // Show error in chat — user's transcribed text in red with error label.
                        // This communicates the failure clearly since the text was added to chat
                        // earlier but no the assistant response arrived.
                        val healthFailing = connectionMonitor.state.value is ConnectionMonitor.ConnectionState.Error
                        // Phone data is not held: resent as plain text it would lose its header.
                        val held = OfflineTurn.holds(event.kind, healthFailing) && text.isNotBlank() && phoneData == null
                        val errorText = if (held) "Waiting for connection: $text" else if (phoneData != null) "⚠️ Could not share phone data." else "⚠️ $text"
                        if (resend == null || !held) withContext(Dispatchers.IO) {
                            chatHistoryManager.appendErrorMessage(errorText)
                        }
                        if (held) {
                            val now = SystemClock.elapsedRealtime()
                            val next = resend?.let { OfflineTurn.Held(text, turnId, it.atMs, images) } ?: OfflineTurn.Held(text, turnId, now, images)
                            conv.heldTurn = OfflineTurn.merge(conv.heldTurn, next)
                            cueHandler.removeCallbacks(heldExpiryRunnable)
                            cueHandler.postDelayed(heldExpiryRunnable, (OfflineTurn.EXPIRY_MS - (now - conv.heldTurn!!.atMs)).coerceAtLeast(1L))
                            AppLogger.i(TAG, "Offline turn: held until the server is back (${text.length} chars, ${event.kind})")
                        }
                        VoiceSessionState.clearPartialReply()
                        VoiceSessionState.setError(event.message)
                        DiagUploader.upload(baseUrl, "turn-error: ${event.message}")
                        if (voiceModeEnabled) {
                            // Without this the turn ends in silence: no reply, no "stopped" cue, and
                            // the user cannot tell whether the assistant is still thinking (a timeout
                            // in a mobile dead spot, for example). Say so, and reopen
                            // the mic so the user can repeat it without the wake word.
                            // The same "lost the connection" line was said for a 5xx or a slow
                            // server too, where the connection was fine. The line now
                            // follows the kind of failure; a cancelled request says nothing.
                            val line = if (held) OfflineTurn.HOLD_LINE else ApiErrorKind.spokenLine(event.kind, healthFailing)
                            AppLogger.i(TAG, "API error kind=${event.kind} healthFailing=$healthFailing")
                            if (line != null) withContext(Dispatchers.Main) {
                                if (!held && errorStreak.miss()) {
                                    // Three failed turns in a row: stop talking about it (END-6).
                                    endWithErrorTone("${errorStreak.count} failed turns in a row", cancelRequest = false)
                                } else {
                                    // "Try again in a minute" is not a prompt to speak: end instead of reopening the mic.
                                    if (held || ApiErrorKind.endsConversation(event.kind)) conv.afterSpeaking = { endConversation() }
                                    speakLocal(line)
                                }
                            }
                        } else {
                            AppLogger.i(TAG, "API error — voice mode is off, staying idle")
                            foreground.update(getString(R.string.notification_voice_mode_off))
                            if (typed) withContext(Dispatchers.Main) { returnToWakeWordListening() }
                        }
                        conv.streamingJob?.cancel()
                    }
                }
            }
        }
    }

    // Each outcome goes to the server only in Settings "Always share" (InboxReport), and is kept
    // with the message on the phone in "When I ask" (LocalInbox).
    private val textFlow = TextReplyFlow(onOutcome = { t, o ->
        InboxUploader.status(this, t, o)
        app.wakelark.texts.LocalInbox.status(this, t, o)
        // Reported only for a line heard to its end (TextReplyFlow.spoken), so a read cut off by
        // a barge-in or an error is never marked read.
        if (o == TextReplyFlow.Outcome.READ && settingsManager.isMarkReadAfterReading()) MessageListener.Hub.markRead(t.key)
    }, requireYes = { !settingsManager.isSendWithoutYes() }, isMuted = { MessageMute.chatMuted(this, it) }) { t, body ->
        AppLogger.i(TAG, "Texts: sending (${body.length} chars)")
        MessageListener.Hub.send(this, t, body)
    }

    // ===== Announcements held through a call =====

    /**
     * A message or timer is waiting while the phone is on a call: check every few seconds
     * and announce it a moment after the call ends.
     */
    private var waitingForCallEnd = false
    private val callEndRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!voiceModeEnabled) { waitingForCallEnd = false; return }
            if (CallState.inCall(this@VoiceService)) { cueHandler.postDelayed(this, CallHold.CALL_POLL_MS); return }
            waitingForCallEnd = false
            AppLogger.i(TAG, "Call ended — announcing what waited")
            cueHandler.postDelayed({ maybeAnnounce() }, CallHold.CALL_END_GRACE_MS)
        }
    }

    private fun waitForCallEnd() {
        if (waitingForCallEnd) return
        waitingForCallEnd = true
        AppLogger.i(TAG, "Phone call in progress — announcements held until it ends")
        cueHandler.postDelayed(callEndRunnable, CallHold.CALL_POLL_MS)
    }

    // ===== Local commands =====

    /** Settings, Phone commands, as a test: on for every command when [directive] (commands/PhoneCommands.kt). */
    private fun commandSwitches(directive: Boolean = false): (PhoneCommand) -> Boolean {
        val base = CommandClaim.switches(settingsManager.getCommandsOff(), directive)
        // Reminders kept by the server: the phone does not catch them, the assistant runs the hook.
        val viaServer = !directive && settingsManager.getReminderDelivery() == app.wakelark.timers.ReminderDelivery.SERVER
        return { c -> base(c) && !(viaServer && c == PhoneCommand.REMINDERS) }
    }

    /** "What can I say?": one spoken sentence, and the full list with examples in the chat. */
    private fun runHelp(text: String) {
        val off = settingsManager.getCommandsOff()
        userLine(text)
        chatHistoryManager.appendAssistantMessage(PhoneCommand.helpText(off))
        speakLocal(PhoneCommand.spokenSummary(off))
    }

    /** "What's on my calendar": read on the phone and said once; the chat holds the same line. */
    private fun runCalendar(text: String, cmd: app.wakelark.calendar.CalendarCommand) {
        userLine(text)
        val line = when {
            !app.wakelark.calendar.CalendarReader.hasPermission(this) -> permissions.askPermissionNow(app.wakelark.setup.JustInTime.Feature.CALENDAR)
            else -> app.wakelark.calendar.CalendarReader.read(this, cmd, settingsManager.getCalendarExclude())
                ?.let { app.wakelark.calendar.CalendarReply.line(cmd, it.events, java.time.ZoneId.systemDefault(), java.time.LocalDate.now(), it.leftOut) }
                ?: app.wakelark.calendar.CalendarReply.ERROR
        }
        conv.afterSpeaking = { endOrKeepListening() }
        sayLocal(line)
    }


    /** The user's words in the chat; not when the text is the assistant's phone directive, which the user did not say. */
    private fun userLine(text: String) { if (!conv.turnFromDirective) chatHistoryManager.appendUserMessage(text) }

    /** [shown]: what the chat holds when it can say more than is worth speaking while driving. */
    private fun sayLocal(line: String, shown: String = line) {
        chatHistoryManager.appendAssistantMessage(shown)
        speakLocal(line)
    }

    /**
     * The work behind a held turn (a fix, a photo). Kept so ending the conversation cancels it,
     * and counted so a callback that outlives the conversation (the camera) can tell it is late
     * (a late sayLocal would speak unprompted and set turnInFlight again).
     */
    private var workJob: kotlinx.coroutines.Job? = null
    private var workGen = 0

    /** A turn the phone handles itself: held in flight, the follow-up window closed, the recognizer stopped. */
    private fun takeTurnLocally() {
        conv.turnInFlight = true
        conv.inFollowUp = false
        cueHandler.removeCallbacks(followUpNoSpeechRunnable)
        stopSttQuietly()
    }

    /** Closes the follow-up window and hands the mic back to the wake word, ahead of [returnToWakeWordListening]. */
    private fun closeListeningWindow() {
        conv.inFollowUp = false
        cueHandler.removeCallbacks(followUpNoSpeechRunnable)
        stopSttQuietly()
        wakeWordEngine.resumeFromTts()
    }

    /** Holds the turn while a fix is taken, which can take seconds; stray recognizer results are ignored meanwhile. */
    private fun holdTurnForWork() {
        workGen++
        takeTurnLocally()
        playStateCue("thinking", settingsManager.getSttAcceptedSound())
        // The same tick a server turn plays, so a 20 second wait is not silence.
        tick.startProcessingTickLoop()
        // The mic stays open for "cancel" while the fix is taken.
        workWaiting = true
        cueHandler.removeCallbacks(workListenRunnable)
        workListenRearms = 0
        cueHandler.postDelayed(workListenRunnable, 300L)
    }

    /** True from the start of a held turn (a fix) until the phone speaks its answer or the turn is cancelled. */
    private var workWaiting = false

    /** Opens the recognizer silently so a spoken "cancel" can end a wait for a fix. No cue, no deadlines. */
    private val workListenRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!conv.turnInFlight || !workWaiting) return
            val st = sttEngine.state.value
            if (st is app.wakelark.stt.AndroidSttEngine.State.Listening || st is app.wakelark.stt.AndroidSttEngine.State.Loading) {
                workListenRearms = 0  // the mic is open (or opening): the budget starts again
            } else {
                try { sttEngine.startListening() } catch (e: Exception) { AppLogger.w(TAG, "Could not listen for cancel during the wait: ${e.message}") }
            }
            // A recognizer error ends the listen without a result, so nothing else would reopen it: look again.
            if (++workListenRearms <= WORK_LISTEN_MAX_REARMS) cueHandler.postDelayed(this, WORK_LISTEN_REARM_MS)
        }
    }

    private var workListenRearms = 0

    /**
     * Anything heard while the phone works on a held turn (a fix): "cancel" and its kin end it with
     * the cancel tone, every other result is dropped and the recognizer reopened for the rest of the wait.
     */
    private fun onUtteranceDuringWork(raw: String) {
        conv.heardWordsThisUtterance = false
        if (app.wakelark.parking.WorkCancel.isCancel(raw)) {
            AppLogger.i(TAG, "Cancel heard while waiting for the phone's work (${raw.trim().length} chars)")
            chatHistoryManager.appendUserMessage(raw.trim())
            stopSttQuietly()
            cancelWithTone()
            return
        }
        AppLogger.d(TAG, "Ignoring STT result during the phone's work: ${raw.trim().length} chars")
        cueHandler.removeCallbacks(workListenRunnable)
        workListenRearms = 0
        cueHandler.postDelayed(workListenRunnable, 400L)
    }

    /**
     * Runs [block] as a held turn. Whatever goes wrong inside it, the turn is released through a
     * spoken [fallback]: an exception here used to crash the service, and a silent failure left
     * turnInFlight set with nothing to clear it.
     */
    private fun launchWork(fallback: String, block: suspend (gen: Int) -> Unit) {
        holdTurnForWork()
        val gen = workGen
        workJob?.cancel()
        workJob = lifecycleScope.launch {
            try {
                block(gen)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e(TAG, "phone work failed", e)
                if (gen == workGen) sayLocal(fallback)
            }
        }
    }

    /** Called when the conversation is torn down: a fix still being waited for must not speak afterwards. */
    private fun cancelWork() {
        workWaiting = false
        cueHandler.removeCallbacks(workListenRunnable)
        workGen++
        workJob?.cancel()
        workJob = null
    }

    // ===== Location ask and message mute =====

    /** One open "Can I use your location?" question at a time (location/LocationAsk). */
    private val locationAsk = app.wakelark.location.LocationAsk()

    /** Ask first: speaks the question and returns true when [text] needs the location and the setting is "ask first". */
    private fun askLocationFirst(text: String): Boolean {
        if (conv.turnFromDirective) return false
        val plan = app.wakelark.location.LocationResolver.plan(settingsManager.getLocationMode(), text, settingsManager.getFixedPlace())
        if (plan != app.wakelark.location.LocationResolver.Plan.AskFirst || locationAsk.hasConsent(text)) return false
        val q = locationAsk.ask(text, SystemClock.elapsedRealtime())
        AppLogger.i(TAG, "Location: asking first")
        beginResult("location_ask")
        userLine(text)
        sayLocal(q.line)
        return true
    }

    /** The answer to the location question, or to its follow-up for a place; true when it was one. */
    private fun answerLocationAsk(text: String): Boolean {
        val step = locationAsk.answer(text, SystemClock.elapsedRealtime())
        when (step) {
            app.wakelark.location.LocationAsk.Step.NotMine -> return false
            is app.wakelark.location.LocationAsk.Step.Ask -> { beginResult("location_ask"); userLine(text); sayLocal(step.line) }
            is app.wakelark.location.LocationAsk.Step.End -> {
                beginResult("location_ask"); userLine(text)
                conv.afterSpeaking = { endConversation() }
                sayLocal(step.line)
            }
            is app.wakelark.location.LocationAsk.Step.Send -> {
                AppLogger.i(TAG, "Location: ${if (step.consent) "allowed for this request" else "place given instead"}")
                // The question and its answer are not turns for the assistant; the request is, once.
                conv.pendingUtterance.setLength(0); conv.pendingUtterance.append(step.text)
                flushUtterance()
            }
        }
        return true
    }

    /** "Mute messages for 30 minutes" / "unmute messages": no settings row, shown on the header line and the Messages summary. */
    private fun handleMessageMute(text: String, on: (PhoneCommand) -> Boolean): Boolean {
        val cmd = MessageMute.parse(forParsing(text)) ?: return false
        // One conversation is a Texts voice command: its switch applies.
        val chatCmd = cmd is MessageMute.Command.MuteChat || cmd is MessageMute.Command.UnmuteChat || cmd == MessageMute.Command.WhatsMuted
        if (chatCmd && !on(PhoneCommand.TEXTS)) return false
        beginResult("message_mute")
        userLine(text)
        val now = System.currentTimeMillis()
        val say = when (cmd) {
            is MessageMute.Command.Mute -> {
                MessageMute.set(this, now + cmd.ms)
                textFlow.setAside()
                AppLogger.i(TAG, "Messages muted for ${cmd.ms / 1000}s")
                MessageMute.muteReply(cmd.ms, java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(now + cmd.ms)))
            }
            MessageMute.Command.Unmute -> if (MessageMute.isMuted(this, now) || MessageMute.chats(this, now).isNotEmpty()) {
                MessageMute.set(this, 0L)
                MessageMute.clearChats(this)
                AppLogger.i(TAG, "Messages unmuted")
                MessageMute.UNMUTE_REPLY
            } else MessageMute.NOT_MUTED_REPLY
            is MessageMute.Command.MuteChat -> {
                val label = cmd.name ?: textFlow.lastConversation()?.let { MessageMute.chatName(it) }
                if (label == null) MessageMute.NO_CHAT_YET_REPLY else {
                    MessageMute.muteChat(this, label, now + cmd.ms, now)
                    textFlow.setAsideMuted()
                    AppLogger.i(TAG, "One chat muted for ${cmd.ms / 1000}s (${if (cmd.name == null) "the last announced" else "named"})")
                    MessageMute.chatMuteReply(label, cmd.ms)
                }
            }
            is MessageMute.Command.UnmuteChat -> {
                val label = cmd.name ?: textFlow.lastConversation()?.let { MessageMute.chatName(it) }
                if (label == null) MessageMute.NO_CHAT_YET_REPLY
                else if (MessageMute.unmuteChat(this, label, now)) { AppLogger.i(TAG, "One chat unmuted"); MessageMute.chatUnmuteReply(label) }
                else MessageMute.chatNotMutedReply(label)
            }
            MessageMute.Command.WhatsMuted -> MessageMute.whatsMutedReply(MessageMute.chats(this, now), now)
        }
        conv.afterSpeaking = { endOrKeepListening() }
        sayLocal(say)
        return true
    }

    // ===== Screens, apps, media and phone controls =====

    /** Opens one of the app's own screens once [line] is spoken; the mic reopens for the next request, as after opening a setting. */
    private fun runOpenScreen(text: String, fromAssistant: Boolean, result: String, line: String, screen: Class<*>) {
        AppLogger.i(TAG, "Open ${screen.simpleName}")
        beginResult(result)
        if (!fromAssistant) userLine(text)
        if (!app.wakelark.navigation.ActivityStarter.canOpenNow(this)) {
            // Android refuses a background start: the tap notification, as "open <app>" does (AppLauncher.openOrNotify), not a dead end.
            val d = app.wakelark.play.AppLauncher.openOrNotify(this, Intent(this, screen)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), "open ${screen.simpleName}", "Open ${getString(R.string.app_name)}")
            conv.afterSpeaking = {
                lastOwnActionAt = SystemClock.elapsedRealtime()
                if (conv.isVoiceActive && voiceModeEnabled) startFollowUpListening(afterReply = true) else endConversation()
            }
            sayLocal(app.wakelark.ui.ScreenCommand.backgroundLine(line, d != app.wakelark.play.Delivered.NOTHING))
            return
        }
        sayThenOpen(line, app.wakelark.ui.ScreenCommand.LOCKED_LINE) { openScreen(screen) }
    }

    /**
     * Says [line], then opens a screen with [open]; [locked] instead when Android will not let the service open one now.
     * With Keep listening on, opening a screen does not end the listening window, so the user need not wake it again:
     * the screen opens and the mic reopens for the next request. Off, the conversation ends (startFollowUpListening).
     */
    private fun sayThenOpen(line: String, locked: String, open: () -> Unit) {
        val canOpen = app.wakelark.navigation.ActivityStarter.canOpenNow(this)
        conv.afterSpeaking = {
            lastOwnActionAt = SystemClock.elapsedRealtime()
            if (canOpen) cueHandler.postDelayed({ open() }, 300L)
            if (conv.isVoiceActive && voiceModeEnabled) startFollowUpListening(afterReply = true) else endConversation()
        }
        sayLocal(if (canOpen) line else locked)
    }

    private fun openScreen(screen: Class<*>) {
        try {
            app.wakelark.navigation.ActivityStarter.start(this, Intent(this, screen)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } catch (e: Exception) { AppLogger.w(TAG, "could not open ${screen.simpleName}: ${e.message}") }
    }

    /** "Play X" and "open <app>" (play/AppCommands): this class only lends it speech and the end of the conversation. */
    private val appCommands by lazy {
        app.wakelark.play.AppCommands(this, settingsManager, object : app.wakelark.play.AppCommandHost {
            override fun userSaid(text: String) { userLine(text) }
            override fun resumeMedia(text: String) = runMediaCommand(text, MediaCommand.PLAY)
            override fun ask(line: String) = sayLocal(line)
            override fun sayAndEnd(line: String) { conv.afterSpeaking = { endOrKeepListening() }; sayLocal(line) }
            override fun sayThen(line: String, afterMs: Long, quiet: Boolean, action: () -> Unit) {
                // Not before the end cue is done and the headset is let go (a spoken cue outlasts the default delay).
                // [quiet] (a player is about to start): no end cue, the headset goes at once.
                if (quiet) { sayThenQuietly(line, afterMs, action); return }
                conv.afterSpeaking = {
                    if (KeepListening.reopenAfterAction(settingsManager.isKeepListening(), voiceModeEnabled) && conv.isVoiceActive) {
                        AppLogger.i(TAG, "Keep listening: reopening the mic after the action")
                        cueHandler.postDelayed({ action() }, 300L)
                        startFollowUpListening()
                    } else {
                        val rel = endConversation(); cueHandler.postDelayed({ action() }, CueTiming.actionDelayMs(afterMs, rel))
                    }
                }
                sayLocal(line)
            }
            override fun holdResult() { directiveLog.hold() }
            override fun playResult(said: String, ok: Boolean) { directiveLog.release(said, ok) }
            override fun runThenSayAndEnd(action: () -> String) {
                val line = action()
                conv.afterSpeaking = { endConversation() }
                sayLocal(line)
            }
        }).also { it.playerDelayMs = MEDIA_AFTER_RELEASE_MS }
    }

    /**
     * "Hey Isaac, pause" and friends, handled on the phone with no server round trip. The
     * conversation ends quietly (no spoken reply, no end cue over the book), then the command
     * goes to the player. Play and skip wait until the headset link is released, so the
     * player gets the earbuds back and does not start under our call link.
     *
     * Pause is sent twice. The recognizer's audio focus had already paused the player, which
     * then resumed by itself when the focus came back, undoing the first pause, and the music
     * played on. The second one lands after the release.
     */
    private fun runMediaCommand(text: String, cmd: MediaCommand, spoken: Boolean = false) {
        AppLogger.i(TAG, "Media command: $cmd")
        userLine(text)
        closeListeningWindow()
        if (cmd == MediaCommand.PAUSE) MediaControl.send(this, cmd)
        if (spoken && cmd != MediaCommand.STOP_LISTENING) {
            // The assistant asked for it, so it answers aloud like every other directive (the result line carries what was said).
            // Talking over the short line drops the hook, so barge-in flushes the same once-guard: the key goes out either way.
            val send = OnceAction { sendMediaAfterRelease(cmd) }
            pendingMediaSend = send
            conv.afterSpeaking = { endConversation(); send.run() }
            sayLocal(cmd.reply)
            return
        }
        directiveLog.finish("", ok = true)  // a media key and a tone: silent by design
        chatHistoryManager.appendAssistantMessage(cmd.reply)
        if (cmd == MediaCommand.STOP_LISTENING) {
            // A silent "Cancel" leaves the user unsure it worked; a short tone is
            // quicker to hear while driving than a spoken line. Hold the
            // headset until the tone has played, as endConversation does.
            cancelWithTone()
            return
        }
        returnToWakeWordListening()
        sendMediaAfterRelease(cmd)
    }

    @Volatile private var pendingMediaSend: OnceAction? = null

    /** A bare "never mind" right after a wake: no reply, no tone, back to the wake word. */
    private fun dismissFalseWake(text: String) {
        AppLogger.i(TAG, "False wake dismissed: '${text.trim().lowercase().trimEnd('.', '!', '?')}'")
        directiveLog.finish("", ok = true)
        closeListeningWindow()
        returnToWakeWordListening()
    }

    private fun sendMediaAfterRelease(cmd: MediaCommand) {
        cueHandler.postDelayed({
            if (!MediaControl.send(this, cmd)) AppLogger.i(TAG, "Media command $cmd: no player found")
        }, MEDIA_AFTER_RELEASE_MS)
        // A player can take a moment to resume after the focus returns; pausing twice is harmless.
        if (cmd == MediaCommand.PAUSE) cueHandler.postDelayed({ MediaControl.send(this, cmd) }, MEDIA_AFTER_RELEASE_MS + 1500L)
    }

    /** Alarms, volume, flashlight (commands/PhoneControls.kt): act, then one short report; a tone stands in for it under Tones. */
    private val phoneControls by lazy { app.wakelark.commands.PhoneControls(this, cueHandler) }

    private fun runPhoneControl(text: String, claim: CommandClaim, ringingAnswered: Boolean) {
        AppLogger.i(TAG, "Phone control: ${claim.command.id}")
        userLine(text)
        conv.turnInFlight = true
        cueHandler.removeCallbacks(followUpNoSpeechRunnable)
        stopSttQuietly()
        phoneControls.run(claim, ringingAnswered) { line, toneOk, after ->
            chatHistoryManager.appendAssistantMessage(line)
            if (after != null) {
                // Silence (mute, volume 0) is applied after the line has been heard, then the conversation ends.
                conv.afterSpeaking = { after(); endOrKeepListening() }
                speakLocal(line)
            } else if (toneOk && settingsManager.getCueMode() == app.wakelark.settings.CueMode.TONES) {
                directiveLog.finish("", ok = true)
                // A done sound of its own: ack_tone is the listening cue, and hearing it with the mic shut read as a bug.
                val ms = cuePlayer.play(app.wakelark.audio.CueRes.id(PhoneControlEnd.DONE_CUE), 1.0f, "tone(phone control done)")
                if (PhoneControlEnd.next(settingsManager.isKeepListening(), voiceModeEnabled) == PhoneControlEnd.Next.REOPEN && conv.isVoiceActive) {
                    cueHandler.postDelayed(convGen.guard {
                        conv.turnInFlight = false
                        endOrKeepListening()
                    }.asRunnable(), CueTiming.releaseAfterMs(ms).coerceAtLeast(150L))
                } else returnToWakeWordListening(releaseAudioAfterMs = CueTiming.releaseAfterMs(ms))
            } else {
                speakLocal(line)
            }
        }
    }

    /** The look queue lives with the camera runner; the conversation resets still clear it from here. */
    private val lookQueue get() = look.lookQueue

    // ── watch mode (camera/WatchGate) ─────────

    /** Nothing else is going on: no turn, question look or call, and the user is not mid-sentence or in a follow-up window. */
    private fun watchIsQuiet(): Boolean =
        voiceModeEnabled && CameraMode.isActive && CameraMode.isWatching && !conv.turnInFlight && !lookQueue.busy && !conv.inFollowUp &&
            !(conv.isVoiceActive && (conv.inContinuation || conv.pendingUtterance.isNotEmpty() || conv.heardWordsThisUtterance)) && !CallState.inCall(this)

    /**
     * A line the phone speaks on its own while idle on the wake word (a watch remark): the
     * earbuds are taken the way an incoming message takes them, then the usual follow-up window.
     */
    private fun speakUnprompted(say: String) {
        if (conv.isVoiceActive) { speakLocal(say); return }
        ConversationAudio.acquire(this)
        conv.turnInFlight = true
        conv.isVoiceActive = true
        conv.inFollowUp = true
        conv.followUpDeadline = 0L
        try { wakeWordEngine.stop() } catch (_: Exception) { }
        cancelUnprompted()
        val r = Runnable {
            unpromptedRunnable = null
            if (!conv.isVoiceActive) return@Runnable
            speakLocal(say)
        }
        unpromptedRunnable = r
        cueHandler.postDelayed(r, 1200L)
    }

    /** The delayed speakLocal of [speakUnprompted], kept so the voice button, a call, the user speaking or the watch stopping can cancel it. */
    private var unpromptedRunnable: Runnable? = null

    /** Removes a remark that has not started yet. True if there was one. */
    private fun cancelUnprompted(): Boolean {
        val r = unpromptedRunnable ?: return false
        cueHandler.removeCallbacks(r)
        unpromptedRunnable = null
        return true
    }


    // ===== Phone data, local speech and chat audio =====


    /** The data for the turn about to be sent (header x-phone-data), taken by [sendToAssistantAndSpeak]. */
    private var phoneDataPayload: String? = null
    /** The turn in flight carries phone data: its reply may not ask for more ([PhoneData.afterOneHop]). */
    private var phoneDataTurn = false

    /** The assistant asked for contacts or messages: off says so and sends nothing; on sends the matches as a new turn. */
    private fun runPhoneData(req: app.wakelark.commands.PhoneData.Request) {
        val g = req.group
        val shared = when (g) {
            app.wakelark.commands.PhoneData.Group.CONTACTS -> settingsManager.isShareContacts()
            app.wakelark.commands.PhoneData.Group.MESSAGES -> settingsManager.getMessageSharing() != app.wakelark.settings.MessageSharing.OFF
        }
        takeTurnLocally()
        beginResult("get_${g.word}")
        conv.afterSpeaking = { endOrKeepListening(force = true) }
        if (!shared) {
            AppLogger.i(TAG, app.wakelark.commands.PhoneData.offLog(g))
            sayLocal(app.wakelark.commands.PhoneData.offLine(g))
            return
        }
        if (g == app.wakelark.commands.PhoneData.Group.CONTACTS && !app.wakelark.calls.Dialer.canRead(this)) {
            sayLocal(permissions.askPermissionNow(app.wakelark.setup.JustInTime.Feature.CONTACTS))
            return
        }
        lifecycleScope.launch {
            val rows = withContext(Dispatchers.IO) {
                when (g) {
                    app.wakelark.commands.PhoneData.Group.CONTACTS ->
                        app.wakelark.commands.PhoneData.contactRows(req.words, app.wakelark.calls.Dialer.contacts(this@VoiceService))
                    app.wakelark.commands.PhoneData.Group.MESSAGES ->
                        app.wakelark.commands.PhoneData.messageRows(app.wakelark.texts.LocalInbox.find(this@VoiceService, req.words), java.time.ZoneId.systemDefault())
                }
            }
            AppLogger.i(TAG, app.wakelark.commands.PhoneData.sentLog(g, rows.size))
            chatHistoryManager.appendAssistantMessage(app.wakelark.commands.PhoneData.chatLine(g, rows.size))
            // No spoken line of its own: the user hears the assistant's answer. The result closes without one.
            directiveLog.finish("", ok = true)
            phoneDataPayload = app.wakelark.commands.PhoneData.header(g, req.words, rows)
            sendToAssistantAndSpeak(app.wakelark.commands.PhoneData.TURN_TEXT)
        }
    }

    /** Closes a phone command's result line as not ok if nothing finished it within 30 s (beginResult). */
    private val resultWatchdog = Runnable { directiveLog.expire() }

    /** When the app last acted on its own (a command result began, a screen was opened): a "no speech" error right after it is a re-listen. */
    private var lastOwnActionAt = Long.MIN_VALUE / 2

    /** The words of the utterance being handled and when they came in (beginResult). */
    private var turnWords = ""
    private var turnWordsAt = Long.MIN_VALUE / 2

    /** Opens the one result line for a phone command; a command that never ends it is closed as not ok after 30 s. */
    private fun beginResult(kind: String) {
        lastOwnActionAt = SystemClock.elapsedRealtime()
        // The phone's own record of what it ran and who asked (the bridge reads it from the phone state): every command that
        // ends in a result line starts one here. Words from an utterance older than 15 s are not this command's.
        val fresh = lastOwnActionAt - turnWordsAt < 15_000L
        val turnBy = if (fresh && conv.turnFromDirective) "assistant" else "user"
        val turnWords = if (fresh) this.turnWords else ""
        app.wakelark.state.ActionLog.start(turnBy, kind, turnWords)
        app.wakelark.state.PhoneStateSync.actionsChanged()
        directiveLog.begin(kind)
        cueHandler.removeCallbacks(resultWatchdog)
        cueHandler.postDelayed(resultWatchdog, 30_000L)
    }

    /** After a phone action: back to the wake word, or with Keep listening on, the mic reopens for the next request. */
    private fun endOrKeepListening(force: Boolean = false) {
        if ((force && voiceModeEnabled || KeepListening.reopenAfterAction(settingsManager.isKeepListening(), voiceModeEnabled)) && conv.isVoiceActive) {
            AppLogger.i(TAG, "Keep listening: reopening the mic after the action")
            startFollowUpListening()
        } else endConversation()
    }

    /**
     * Speak a line the phone wrote itself (text-message flow), then reopen the mic via the
     * normal onSpeakingDone path. turnInFlight blocks stray STT results meanwhile.
     * [isPrivate]: the line may hold a message or a caller, so the log shows only its length. Only text and
     * call lines are private: everything else the phone says is logged as text for the desk rig.
     */
    private fun speakLocal(
        text: String,
        isPrivate: Boolean = app.wakelark.util.LogText.isPrivate(
            textFlow.state == TextReplyFlow.State.IDLE, callFlow.state == app.wakelark.calls.CallFlow.State.IDLE),
    ) {
        if (!TypedTurn.speaks(conv.typedTurn, voiceModeEnabled)) { speakSilently(text); return }
        directiveLog.finish(text)
        conv.turnInFlight = true
        workWaiting = false
        cueHandler.removeCallbacks(workListenRunnable)
        cueHandler.removeCallbacks(followUpNoSpeechRunnable)
        // A countdown whose line is cut in by an announcement must not fire mid-line; onSttReady re-posts it
        // from the kept deadline. The wake-to-STT start chain and its "Listening" cue
        // are dropped too: the line is not a listening window. The follow-up after the line re-arms both.
        cueHandler.removeCallbacks(textCountdownRunnable)
        abortPendingSttStart()
        conv.pendingListenCue = null
        requestSpeechFocus()
        stopSttQuietly()
        // Over the body of a message being read, any speech stops the read-out (AnnounceStop); over every other line, the wake phrase only.
        bargeIn.armBargeIn(talkOver = AnnounceStop.talkOverAllowed(textFlow.state))
        VoiceSessionState.setSpeaking()
        if (isPrivate) ttsEngine.speakPrivate(text) else ttsEngine.speak(text)
    }

    /**
     * Transient audio focus for a line the phone says on its own: idle announcements asked for none, so a
     * song played under "Timer is done.". The same listener the recognizer uses, so one
     * abandon in returnToWakeWordListening gives it back. A refusal (a live call) changes nothing here.
     */
    private fun requestSpeechFocus() {
        try {
            (getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager)?.requestAudioFocus(
                app.wakelark.diag.AudioDiagnostics.focusListener, android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        } catch (_: Exception) { }
    }

    /** The device sound goes to now is marked private; logs why not when it is not. */
    private fun onPrivateDevice(what: String = "Incoming message kept unread"): Boolean {
        val connected = app.wakelark.audio.ConnectedDevices.read(this)
        val book = app.wakelark.settings.DeviceStore.load(settingsManager)
        if (book.privateRoute(connected) != null) return true
        if (app.wakelark.testmode.TestMode.privateSpeaker) { AppLogger.i(TAG, "$what: read aloud, test mode counts the speaker as private"); return true }
        val where = book.primary(connected)?.name?.let { "$it is not marked private" } ?: "no private device connected (phone speaker)"
        AppLogger.i(TAG, "$what, not read aloud: $where")
        return false
    }


    /** Says [line], then lets the headset go at once with no end cue and runs [action]: a player is about to start (music apps, the chat's audio). */
    private fun sayThenQuietly(line: String, afterMs: Long, action: () -> Unit) {
        conv.afterSpeaking = {
            closeListeningWindow()
            returnToWakeWordListening()
            cueHandler.postDelayed({ action() }, CueTiming.actionDelayMs(afterMs, 0L))
        }
        sayLocal(line)
    }

    /** The newest audio card in the chat, for "play the podcast". */
    private fun latestAudioPath(): String? = chatHistoryManager.load().lastOrNull { it.audio != null }?.audio

    private fun runChatAudio(text: String, cmd: app.wakelark.commands.ChatAudioCommand, path: String, fromAssistant: Boolean) {
        AppLogger.i(TAG, "Chat audio: ${cmd.javaClass.simpleName}")
        beginResult("chat_audio")
        if (!fromAssistant) userLine(text)
        // The player starts once the headset is let go, with no end cue: as when a music app is started.
        fun thenQuietly(line: String, action: () -> Unit) = sayThenQuietly(line, 0L, action)
        val audio = app.wakelark.ui.ChatAudio
        when (cmd) {
            is app.wakelark.commands.ChatAudioCommand.Play -> thenQuietly("Playing ${app.wakelark.ui.AudioTag.title(path)}.") { audio.play(this, path) }
            is app.wakelark.commands.ChatAudioCommand.Resume -> thenQuietly("Resuming.") { audio.resume(this) }
            // Paused while the conversation holds the audio; a pause asked for is kept when it lets go.
            is app.wakelark.commands.ChatAudioCommand.Pause -> { audio.pause(byUser = true); conv.afterSpeaking = { endConversation() }; sayLocal("Paused.") }
            is app.wakelark.commands.ChatAudioCommand.Stop -> { audio.stop(); conv.afterSpeaking = { endConversation() }; sayLocal("Stopped.") }
            // The seek is made now; the file carries on from there when the conversation lets go of the audio.
            is app.wakelark.commands.ChatAudioCommand.Seek -> {
                audio.seekBy(cmd.ms)
                val secs = kotlin.math.abs(cmd.ms) / 1000
                thenQuietly(if (cmd.ms < 0) "Back $secs seconds." else "Forward $secs seconds.") { if (!audio.playing) audio.resume(this) }
            }
        }
    }

    /** A reply as shown and spoken: no [[do: ...]] and no [[audio: ...]] tags. */
    private fun replyShown(full: String): String = app.wakelark.ui.ModelTag.strip(app.wakelark.ui.AudioTag.strip(full.replace(PHONE_DIRECTIVE, ""))).trim()

    /** Each [[audio: <path>]] in a reply becomes a player card under it in the chat (ui/ChatAudio.kt). */
    private fun addAudioCards(full: String) {
        // A /part approval card: the render and View 3D, under the reply text (ui/ModelViewer.kt).
        // A model line with no picture ("show the model"): the viewer opens at once.
        if (!app.wakelark.ui.ModelTag.cards(full).any()) app.wakelark.ui.ModelTag.modelPath(full)?.let { app.wakelark.ui.ModelTag.open(this, it) }
        app.wakelark.ui.ModelTag.cards(full).forEach { c ->
            AppLogger.i(TAG, "Part card${if (c.url != null) " with viewer" else ""}")
            chatHistoryManager.appendPartCard(getString(R.string.part_card_label), c.image, c.url)
        }
        app.wakelark.ui.AudioTag.paths(full).forEach { p ->
            AppLogger.i(TAG, "Audio card: ${app.wakelark.ui.AudioTag.title(p)}")
            chatHistoryManager.appendAssistantMessage(app.wakelark.ui.AudioTag.title(p), audio = p)
        }
    }

    // ===== Alerts =====


    /** Every alert that arrives goes in the chat, read aloud or not: a typed reply answers it like any message. */
    private fun showAlertsInChat(batch: List<app.wakelark.alerts.Alert>) {
        if (!::chatHistoryManager.isInitialized) return
        batch.forEach { chatHistoryManager.appendAssistantMessage(app.wakelark.alerts.Alerts.chatLine(it), fromTexts = true) }
    }

    /**
     * The one announce queue: a finished timer first, then a held alert, then a waiting message,
     * each if now is a good moment (announceWait: the assistant not mid-reply, no question open,
     * the user not mid-sentence). When idle on the wake word, it takes the earbuds like a wake
     * does (startAnnouncement). Returns true if it started speaking.
     */
    /** An incoming message is about to be said: it may interrupt a held reply, and the chat shows it. */
    private fun noteAnnouncedText(say: String) {
        if (Interruptions.textInterrupts(hasHeldReply, conv.pausedByUser, SystemClock.elapsedRealtime() - conv.heldAt)) interruptions.interrupted(Interruptions.Reason.TEXT, SystemClock.elapsedRealtime())
        chatHistoryManager.appendAssistantMessage(TextReplyFlow.shown(say), fromTexts = true)
    }

    private fun maybeAnnounce(): Boolean {
        if (CallState.inCall(this)) {
            if (textFlow.hasUnread || timers.timerQueue.isNotEmpty() || alertVoice.heldAlerts.isNotEmpty()) waitForCallEnd()
            return false
        }
        if (timers.maybeAnnounceTimer()) return true
        if (alertVoice.maybeAnnounceAlerts()) return true
        if (MessageMute.isMuted(this)) {
            if (textFlow.hasUnread) AppLogger.i(TAG, "Incoming message kept unread: messages are muted (${MessageMute.status(this)})")
            return false
        }
        if (!voiceModeEnabled || !textFlow.hasUnread) return false
        when (announceWait()) {
            AnnounceGate.Wait.NONE -> Unit
            AnnounceGate.Wait.FLOW -> {
                // Said when the conversation ends (returnToWakeWordListening), not into someone's "yes".
                AppLogger.i(TAG, "Incoming message held: a question or countdown is open")
                conv.textHeldByFlow = true
                return false
            }
            AnnounceGate.Wait.SENTENCE -> {
                // Announced after this turn instead, from onSpeakingDone.
                AppLogger.i(TAG, "Incoming message held: the user is mid-sentence")
                return false
            }
            else -> return false
        }
        // Read aloud only on a device marked private (Settings, Wake word, Devices); the phone speaker never is.
        // Otherwise the message stays a silent notification from its own app, and "any new texts" reads it.
        if (!onPrivateDevice()) return false
        if (conv.isVoiceActive) {
            val say = textFlow.announceNext() ?: return false
            AppLogger.i(TAG, "Announcing an incoming message mid-conversation")
            noteAnnouncedText(say)
            speakLocal(say)
            return true
        }
        // Idle: announce only into the earbuds. With no headset the phone would read the
        // message out on its speaker to whoever is in the room; it stays unread instead,
        // for "any new texts".
        ConversationAudio.acquire(this, why = "an incoming message")
        if (!ConversationAudio.holding) {
            AppLogger.i(TAG, "Incoming message kept unread: no earbuds connected")
            return false
        }
        val say = textFlow.announceNext() ?: run { ConversationAudio.release(this, why = "nothing to announce"); return false }
        AppLogger.i(TAG, "Announcing an incoming message from idle")
        noteAnnouncedText(say)
        // A reaction needs no answer: after it, the next waiting message or the end of the conversation.
        startAnnouncement(say, opensMic = true, isPrivate = true,
            after = if (textFlow.announcedReaction) ({ if (!maybeAnnounce()) endConversation() }) else null)
        return true
    }

    /**
     * The conversation's own question is open: the last reply asked something, or a call cut a reply off and its
     * carry-on question is still to come or waiting for an answer. Announcements wait like they do for MidFlow.
     */
    private fun threadOpen() = conv.replyAsked || conv.carryOnOffered || conv.carryOnAfterConversation ||
        (interruptions.reason == Interruptions.Reason.CALL && hasHeldReply)

    /** The shared gate for timers, alerts and texts (AnnounceGate in TimerAnnouncer.kt). */
    private fun announceWait(replyFlowOpen: Boolean = textFlow.state != TextReplyFlow.State.IDLE) = AnnounceGate.wait(
        conv.turnInFlight, midFlow() || threadOpen(), replyFlowOpen,
        midSentence = conv.isVoiceActive && (conv.inContinuation || conv.pendingUtterance.isNotEmpty() || conv.heardWordsThisUtterance))


    /**
     * Starts a conversation from idle to say a timer, alert or text: the wake listener stops and,
     * once the earbud call link has had [delayMs] to open (so the first words are not swallowed),
     * the line is spoken. [opensMic] keeps the mic open for an answer; [after] runs instead when
     * the line ends. [isPrivate] null keeps speakLocal's own default (a timer line).
     */
    private fun startAnnouncement(line: String, opensMic: Boolean, isPrivate: Boolean? = null, delayMs: Long = 1200L, after: (() -> Unit)? = null) {
        conv.turnInFlight = true
        conv.isVoiceActive = true
        if (opensMic) { conv.inFollowUp = true; conv.followUpDeadline = 0L }
        conv.announcementAsks = opensMic
        try { wakeWordEngine.stop() } catch (_: Exception) { }
        cueHandler.postDelayed(convGen.guard {
            if (after != null) conv.afterSpeaking = after
            if (isPrivate == null) speakLocal(line) else speakLocal(line, isPrivate = isPrivate)
        }.asRunnable(), delayMs)
    }

    // ===== Calls =====

    private val callFlow by lazy {
        val prefs = getSharedPreferences("call_choices", MODE_PRIVATE)
        CallFlow(
            contacts = { Dialer.contacts(this) },
            remembered = { name -> prefs.getLong(name, -1L).takeIf { it >= 0 } },
            remember = { name, id -> prefs.edit().putLong(name, id).apply() },
            requireYes = { !settingsManager.isSendWithoutYes() },
        )
    }

    // ===== Back to the wake word =====

    /** The cancel tone, then the mic reopens for the next request instead of going back to the wake word (Keep listening). */
    private fun cancelToneThenKeepListening() {
        val toneMs = cuePlayer.play(R.raw.cancel_tone, 1.0f, "tone(cancel)")
        conv.textCountdown = false; conv.callCountdown = false
        cueHandler.removeCallbacks(textCountdownRunnable)
        conv.afterSpeaking = null
        cueHandler.postDelayed(convGen.guard {
            conv.turnInFlight = false
            endOrKeepListening()
        }.asRunnable(), CueTiming.releaseAfterMs(toneMs).coerceAtLeast(150L))
    }

    /** The cancelled tone (two falling notes), then back to the wake word once it has played. */
    private fun cancelWithTone() {
        // Always the tone, never "Cancelled." (CNF-8): a spoken ending to a request is heard as a reply.
        dropQueuedDirectives("Cancelled")
        val toneMs = cuePlayer.play(R.raw.cancel_tone, 1.0f, "tone(cancel)")
        returnToWakeWordListening(releaseAudioAfterMs = CueTiming.releaseAfterMs(toneMs))
    }

    private fun returnToWakeWordListening(releaseAudioAfterMs: Long = 0L) {
        // The reply had more phone commands: the next one runs before the conversation ends.
        if (runQueuedDirective()) return
        conv.typedTurn = false
        VoiceSessionState.clearPartialReply()
        // Everything delayed that belonged to this conversation is stale from here (ConversationGen).
        convGen.bump()
        conv.chatAfterSettingShown = false  // the conversation ended on a changed setting: its screen stays up
        conv.pendingQuestion = null
        conv.carryOnOffered = false
        conv.replyAsked = false
        // Stays set until askCarryOn runs, so nothing is announced ahead of the carry-on question.
        val carryOnCall = conv.carryOnAfterConversation
        // A text that interrupted a held reply has been dealt with: the reply goes on from its sentence (Interruptions).
        val carryOnText = interruptions.textHandled(hasHeldReply)
        // A look still out belongs to it too.
        conv.lookJob?.cancel(); conv.lookJob = null
        lookQueue.clear()
        bargeIn.disarmBargeIn()
        cancelUnprompted()
        cancelWork()
        timers.timerAnnouncer.clear()
        conv.parkingOfferAtMs = 0L
        locationAsk.reset()
        // The follow-up window after a finished reply is over: "go back" is the player's again.
        conv.replyLogDone = false
        textFlow.reset()
        callFlow.reset()
        conv.afterSpeaking = null
        conv.textCountdown = false
        conv.callCountdown = false
        cueHandler.removeCallbacks(textCountdownRunnable)
        // Cancel any pending STT start from a prior wake word detection — do FIRST
        abortPendingSttStart()
        conv.inFollowUp = false
        conv.followUpDeadline = 0L
        conv.turnInFlight = false
        conv.pendingListenCue = null
        cueHandler.removeCallbacks(continuationTimeoutRunnable)
        conv.inContinuation = false
        conv.continuationCount = 0
        conv.pendingUtterance.setLength(0)
        conv.heardWordsThisUtterance = false
        // Give the audio focus back so a paused audiobook or song resumes.
        cueHandler.postDelayed({
            if (!conv.isVoiceActive) (getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager)
                ?.abandonAudioFocus(app.wakelark.diag.AudioDiagnostics.focusListener)
        }, releaseAudioAfterMs)
        if (releaseAudioAfterMs > 0L) {
            cueHandler.postDelayed({ if (!conv.isVoiceActive) idleLink.releaseLinkAfterConversation() }, releaseAudioAfterMs)
        } else {
            idleLink.releaseLinkAfterConversation()
        }
        DiagUploader.upload(settingsManager.getServerUrl(), "idle")
        AppLogger.i(TAG, "Returning to wake word listening state")
        conv.isVoiceActive = false
        // A text or timer held back because a question was open, or an alert held mid-conversation, is said now;
        // after a call's carry-on question instead, when that thread ends (textHeldByFlow stays set for it).
        if (!carryOnCall) {
            if (conv.textHeldByFlow || alertVoice.heldAlerts.isNotEmpty()) cueHandler.postDelayed(convGen.guard {
                if (!conv.isVoiceActive && (textFlow.hasUnread || timers.timerQueue.isNotEmpty() || alertVoice.heldAlerts.isNotEmpty())) maybeAnnounce()
            }.asRunnable(), releaseAudioAfterMs + 1200L)
            conv.textHeldByFlow = false
        }
        conv.callAnnounceActive = false
        if (carryOnText) cueHandler.postDelayed(convGen.guard { callHold.resumeHeldFromIdle("the text was handled") }.asRunnable(), releaseAudioAfterMs + 1500L)
        if (carryOnCall) cueHandler.postDelayed(convGen.guard { callHold.askCarryOn() }.asRunnable(), releaseAudioAfterMs + 1500L)
        conv.questionMisses = 0
        conv.blankSpeechMisses = 0
        conv.fillerTickPending = false
        tick.stopProcessingTickLoop()
        VoiceSessionState.setIdle()
        try {
            sttEngine.stopListening()
        } catch (e: Exception) { }
        if (pendingSttReload && SttReloadPolicy.reloadNow(manualMicOverride, conv.isVoiceActive)) {
            pendingSttReload = false
            sttEngine.reloadRecognizer()
            AppLogger.i(TAG, "Recognizer reloaded now that the conversation is over (Settings changed during it)")
        }
        if (!manualMicOverride && voiceModeEnabled) {
            startWakeWordListening()
        } else if (!voiceModeEnabled) {
            AppLogger.i(TAG, "Voice mode disabled — staying idle")
            foreground.update(getString(R.string.notification_voice_mode_off))
        }
        if (conv.typedQueue != null) cueHandler.post { runQueuedTyped() }
        else if (conv.heldTurn != null) cueHandler.post { sendHeldIfReady() }
    }

    // ===== Voice mode on and off (the sleep timer runs in SleepTimerRunner) =====

    /** Voice mode on or off, from the button or the Sleep timer. Off also lets the CPU sleep (the 2 h lease used to run on after "off"). */
    private fun applyVoiceMode(on: Boolean, why: String) {
        if (!on) dropQueuedDirectives("Voice mode off")
        voiceModeEnabled = on
        if (on) powerHolds.acquireWakeLock() else powerHolds.releaseWakeLock()
        powerHolds.updateScreenHold(why)
        syncVoiceModeState()
        foreground.rebuildWithCurrentState()
    }

    private fun syncVoiceModeState() {
        sleepRunner.sleepTimerSchedule()
        if (voiceModeEnabled) {
            if (!manualMicOverride && !conv.isVoiceActive) {
                startWakeWordListening()
            }
            return
        }

        AppLogger.i(TAG, "Voice mode disabled — stopping all voice activity")
        val wasBusy = conv.isVoiceActive || conv.inFollowUp || conv.turnInFlight
        conv.streamingJob?.cancel()
        conv.streamingJob = null
        // An open conversation is closed properly, before the TTS stop, so no follow-up timer re-speaks a question or plays the end tone.
        if (wasBusy) returnToWakeWordListening()
        tick.stopProcessingTickLoop()
        conv.isVoiceActive = false
        overrideHandler.removeCallbacks(manualMicSafetyRunnable)
        manualMicOverride = false
        try { wakeWordEngine.stop() } catch (_: Exception) { }
        stopSttQuietly()
        try { ttsEngine.stop() } catch (_: Exception) { }
        ConversationAudio.release(this, why = "voice mode off")
        VoiceSessionState.setIdle()
        foreground.update(getString(R.string.notification_voice_mode_off))
    }

    // ===== Settings refresh =====

    private fun refreshFromSettings() {
        AppLogger.i(TAG, "Refreshing runtime settings for VoiceService")
        refreshRuntimeSettings()
        foreground.rebuildWithCurrentState()
        powerHolds.updateScreenHold("settings changed")
    }

    private fun refreshRuntimeSettings() {
        voiceModeEnabled = settingsManager.isVoiceModeEnabled()
        sleepRunner.sleepTimerSchedule()
        // Read here too so the notification's "Missed wake" action follows the switch on Save.
        app.wakelark.diag.WakeClips.enabled = settingsManager.isWakeClips()
        assistantApi.setTimeout(settingsManager.getApiTimeout())

        ttsEngine.apply {
            setSpeechRate(settingsManager.getTtsSpeechRate())
            setPitch(settingsManager.getTtsPitch())
            setPreferredVoiceName(settingsManager.getTtsVoiceName())
        }

        // Guard: do NOT reload the STT recognizer while manual mic is active.
        // pauseForManualMic() calls sttEngine.stopListening() but does NOT destroy the
        // SpeechRecognizer — MainActivity still holds a reference to it. Destroying it here
        // would leave MainActivity's instance stale, causing Error 11 on next startListening().
        // The manual mic recognizer will be refreshed via the 30s safety timeout in pauseForManualMic()
        // or on the next full VoiceService.start.
        if (manualMicOverride) {
            AppLogger.i(TAG, "refreshRuntimeSettings: manual mic active — skipping recognizer reload (deferred)")
        } else {
            sttEngine.apply {
                setSilenceTimeout(settingsManager.getSilenceTimeout())
                answerPauseMs = settingsManager.getAnswerPauseMs()
                shortGraceMs = Patience.effective(settingsManager.getPatience()).quickCommandWaitMs
                wordFixes = WordFixes.parse(settingsManager.getWordFixes())
                extraHints = wordFixes.hints
                // Coming back from Settings once destroyed the recognizer under a
                // sentence the user had just said, and nothing re-armed it for 1 min 48 s. With a
                // conversation open the rebuild waits for the next idle.
                if (SttReloadPolicy.reloadNow(manualMicActive = false, voiceActive = conv.isVoiceActive)) reloadRecognizer()
                else {
                    pendingSttReload = true
                    AppLogger.i(TAG, "refreshRuntimeSettings: a conversation is open — recognizer reload waits for idle")
                }
            }
        }

        // The assistant name is part of it: a rename can move the phrase between engines
        // with the phrase itself unchanged (WakeListenerSetup).
        val setup = wakeSetup()
        val wakeSettingsChanged = !::wakeWordEngine.isInitialized || WakeListenerSetup.needsRebuild(lastWakeSetup, setup)

        if (wakeSettingsChanged) {
            if (::wakeWordEngine.isInitialized) {
                try {
                    wakeWordEngine.stop()
                } catch (_: Exception) {
                }
            }
            AppLogger.i(TAG, "Wake settings changed (engine ${if (lastWakeSetup?.onDevice == setup.onDevice) "unchanged" else "now ${if (setup.onDevice) "on-device" else "Google"}"}) - rebuilding the listener")
            wakeWordEngine = createWakeEngine(setup)
            lastWakeSetup = setup
            applyFilterPolicy()
        } else {
            AppLogger.d(TAG, "Wake word settings unchanged — skipping engine recreate")
            applyFilterPolicy()
        }

        if (!voiceModeEnabled) {
            syncVoiceModeState()
            return
        }

        if (!manualMicOverride && !conv.isVoiceActive) {
            startWakeWordListening()
        } else {
            AppLogger.i(
                TAG,
                "Runtime settings refreshed while voice path active or manually overridden; wake re-arm deferred"
            )
        }
    }

    private fun pauseForManualMic() {
        AppLogger.i(TAG, "Pausing wake-word service for manual mic capture")
        manualMicOverride = true
        tick.stopProcessingTickLoop()
        try { wakeWordEngine.stop() } catch (_: Exception) { }
        stopSttQuietly()
        foreground.update(getString(R.string.notification_listening))

        // Safety: auto-reset manualMicOverride after 30s in case RESUME intent was lost
        overrideHandler.removeCallbacks(manualMicSafetyRunnable)
        overrideHandler.postDelayed(manualMicSafetyRunnable, 30_000L)
    }

    private fun resumeAfterManualMic() {
        AppLogger.i(TAG, "Resuming wake-word service after manual mic capture")
        overrideHandler.removeCallbacks(manualMicSafetyRunnable)
        manualMicOverride = false
        if (!conv.isVoiceActive) {
            returnToWakeWordListening()
        }
    }

    // ===== Processing tick: ProcessingTick.kt =====

    // ===== Session guard: calls and stalled listens =====

    private var stuckIdleSince = 0L
    /** A Settings save arrived while a conversation was open; the recognizer is rebuilt when it ends. */
    private var pendingSttReload = false

    private val sessionGuard: Runnable = object : Runnable {
        override fun run() {
            try { checkSession() } catch (e: Exception) { AppLogger.e(TAG, "session guard failed", e) }
            cueHandler.postDelayed(this, 1_000L)
        }
    }

    private val voipWatch = VoipDetector.Watch()
    /** Plays tones and spoken cues; its soundsUntilMs says whether one is still sounding. */
    private val cuePlayer by lazy { app.wakelark.audio.CuePlayer(this) { settingsManager.getCueVolume() } }

    /**
     * Another app's voice call (WhatsApp, Meet, ...) counts as a phone call, also while this
     * app holds the headset and the audio mode therefore says nothing (VoipDetector). Once a second.
     */
    private fun lookForVoip() {
        val snap = VoipDetector.snapshot(this)
        val kws = if (::wakeWordEngine.isInitialized) wakeWordEngine as? KwsWakeWordEngine else null
        val own = VoipDetector.Own(
            recordingVoiceComm = if (kws != null && kws.isListening && kws.audioSource == android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION) 1 else 0,
            playing = ttsEngine.state.value is AndroidTtsEngine.State.Speaking || SystemClock.elapsedRealtime() < cuePlayer.soundsUntilMs,
        )
        val was = voipWatch.active
        val now = voipWatch.look(snap != null && VoipDetector.foreignCall(snap, own))
        CallState.voipActive = now
        if (now != was) AppLogger.i(TAG, "Another app's voice call ${if (now) "started" else "ended"} (recording ${snap?.recordingVoiceComm}, playing ${snap?.playingVoiceComm})")
    }

    /** Once a second: a call starting mid-conversation, and a conversation that is open but dead. */
    private fun checkSession() {
        lookForVoip()
        checkWakeListener()
        if (!conv.isVoiceActive) { stuckIdleSince = 0L; conv.speakIdleSince = 0L; return }
        // The call was answered while "Call from..." was still being said.
        if (CallAnnounce.answeredDuringLine(conv.callAnnounceActive, (getSystemService(AUDIO_SERVICE) as android.media.AudioManager).mode)) {
            callHold.abortForCall("the call was answered during the announcement"); return
        }
        val exempt = conv.callAnnounceActive
        if (CallInterrupt.shouldAbort(true, CallState.inCall(this), exempt)) { callHold.abortForCall("a call started"); return }
        val now = SystemClock.elapsedRealtime()
        val idle = StuckListen.idleNow(
            voiceActive = true,
            listening = sttEngine.state.value is AndroidSttEngine.State.Listening,
            speaking = ttsEngine.state.value is AndroidTtsEngine.State.Speaking,
            turnInFlight = conv.turnInFlight,
            startingUp = conv.wakeToSttTransitionInFlight || awaitingReady,
        )
        stuckIdleSince = StuckListen.track(idle, stuckIdleSince, now)
        if (StuckListen.stuck(stuckIdleSince, now)) {
            stuckIdleSince = 0L
            endWithErrorTone("open for ${StuckListen.AFTER_MS}ms without listening, speaking or waiting on a reply")
            return
        }
        // A turn in flight with nothing behind it: a speak() the engine took but never played.
        val mute = SpeakWatchdog.idleNow(
            voiceActive = true,
            turnInFlight = conv.turnInFlight,
            speaking = ttsEngine.state.value is AndroidTtsEngine.State.Speaking,
            listening = sttEngine.state.value is AndroidSttEngine.State.Listening,
            streamActive = conv.streamingJob?.isActive == true,
            jobActive = conv.lookJob?.isActive == true || watchMode.busy || workWaiting,
            startingUp = conv.wakeToSttTransitionInFlight || awaitingReady,
        )
        conv.speakIdleSince = SpeakWatchdog.track(mute, conv.speakIdleSince, now)
        if (SpeakWatchdog.stuck(conv.speakIdleSince, now)) {
            conv.speakIdleSince = 0L
            endWithErrorTone("a turn was in flight for ${SpeakWatchdog.AFTER_MS}ms with no speech, reply or job behind it")
        }
    }

    /**
     * Idle with voice mode on, the wake listener should be running. If it is not for a few seconds
     * (its loop died, the microphone was taken, a restart left it unarmed), start it again with a
     * backoff.
     */
    private fun checkWakeListener() {
        if (!::wakeWordEngine.isInitialized || !enginesStarted) return
        val expected = voiceModeEnabled && !conv.isVoiceActive && !manualMicOverride && !conv.wakeToSttTransitionInFlight &&
            !CallState.inCall(this) && !CallState.voipActive
        if (wakeRearm.shouldRearm(SystemClock.elapsedRealtime(), expected, wakeWordEngine.isListening)) {
            AppLogger.w(TAG, "Wake listener is not running while idle — starting it again (attempt ${wakeRearm.attempts()})")
            startWakeWordListening()
        }
    }

    // ===== Cues =====

    /**
     * Spoken status cue when SpokenCues has the file, else the configured tone.
     * Returns the clip length in ms (0 if nothing played) so callers can wait it out.
     */
    private fun playStateCue(key: String, fallbackSound: String?): Long {
        if (key == "thinking" && conv.typedTurn) return 0L  // the user is looking at the screen: no "heard you" tone
        val f = SpokenCues.file(this, key)
        // The tone branch used to return 0, so the headset was released 200 ms in, into a 505 ms
        // end tone. Every branch now returns the real clip length.
        val ms = when {
            f != null -> cuePlayer.play(0, 1.0f, "spoken($key)", f)
            fallbackSound != null && fallbackSound != "none" -> cuePlayer.play(cuePlayer.resolve(fallbackSound), 1.0f, "tone($key)")
            else -> 0L
        }
        // The thinking tick starts when this tone has finished.
        if (key == "thinking") conv.thinkingCueEndsAt = SystemClock.elapsedRealtime() + ms
        return ms
    }

    // ===== Wake lock and screen hold: PowerHolds.kt =====

    // ===== System callbacks =====

    /** Android 15+ ends a foreground service that ran past its type's time limit. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        AppLogger.w(TAG, "Foreground service time limit reached (type=$fgsType)")
        super.onTimeout(startId, fgsType)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= 15) AppLogger.w(TAG, "Memory pressure: trim level $level")
    }

    /** The route watch for the Auto road-noise filter; unregistered in [onDestroy] so the service is not leaked. */
    private var routeCallback: android.media.AudioDeviceCallback? = null

    override fun onDestroy() {
        settingsManager.unregisterChangeListener(settingsListener)
        cueHandler.removeCallbacks(settingsRefresh)
        sleepRunner.stop()
        app.wakelark.alerts.AlertCenter.stop()
        routeCallback?.let { cb ->
            try { (getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager).unregisterAudioDeviceCallback(cb) } catch (_: Exception) { }
        }
        routeCallback = null
        idleLink.stop()
        CameraMode.onLookTapped = null
        CallState.voipActive = false
        AppLogger.i(TAG, "VoiceService destroyed")
        MessageListener.Hub.onIncoming = null
        MessageListener.Hub.onClear = null
        MessageListener.Hub.onRinging = null
        TimerManager.Hub.onFired = null
        TimerManager.Hub.onDismissed = null
        cueHandler.removeCallbacks(callEndRunnable)
        cueHandler.removeCallbacks(sessionGuard)
        // The service is gone: nothing it scheduled may keep running or keep it alive.
        cueHandler.removeCallbacks(periodicDiagUpload)
        cueHandler.removeCallbacks(wakeRearmRunnable)
        convGen.bump()
        // Both handlers run on the main looper and outlive the service: nothing scheduled on them may fire after it.
        cueHandler.removeCallbacksAndMessages(null)
        overrideHandler.removeCallbacksAndMessages(null)
        conv.lookJob?.cancel()
        CameraMode.onWatchFrame = null
        AssistantApiClient.extraHeaders = null
        AssistantApiClient.locationHeaders = null
        if (::assistantApi.isInitialized) try { assistantApi.close() } catch (_: Exception) { }
        phoneControls.cancelPending()
        ConversationAudio.release(this, why = "service stopped")
        foreground.hasEnteredForeground = false
        enginesStarted = false
        // Unregister power receiver first
        powerConnectionReceiver?.let {
            try {
                if (powerReceiverRegistered) {
                    unregisterReceiver(it)
                }
            } catch (e: Exception) {
            }
            powerConnectionReceiver = null
            powerReceiverRegistered = false
        }
        try {
            try {
                try { connectionMonitor.shutdown() } catch (e: Exception) { AppLogger.e(TAG, "ConnectionMonitor shutdown error", e) }
                try { sttEngine.shutdown() } catch (e: Exception) { AppLogger.e(TAG, "STT shutdown error", e) }
                try { ttsEngine.shutdown() } catch (e: Exception) { AppLogger.e(TAG, "TTS shutdown error", e) }
                try { wakeWordEngine.release() } catch (e: Exception) { AppLogger.e(TAG, "WakeWord release error", e) }
            } finally {
                tick.stopProcessingTickLoop()
                VoiceSessionState.setIdle()
            }
        } finally {
            powerHolds.releaseWakeLock()
            powerHolds.releaseScreenHold()
            // Nothing watches the devices while the service is down, so a "mic was silent" mark cannot be trusted after it.
            app.wakelark.audio.MicGuardState.clearAll().forEach { AppLogger.i(TAG, "$it: silent mic mark dropped with the service; its mic is tried again") }
            super.onDestroy()
        }
    }

    // ===== Helper wiring =====
    // Kept last in the file: the source-guard tests take the first "fun name(", and these overrides share names with the real ones.

    private val tick: ProcessingTick by lazy {
        ProcessingTick(conv, cueHandler, object : ProcessingTick.Host {
            override val settings get() = settingsManager
            override val tts get() = ttsEngine
            override val cuePlayer get() = this@VoiceService.cuePlayer
        })
    }

    private val callVoice: CallVoice by lazy {
        CallVoice(this, conv, cueHandler, object : CallVoice.Host {
            override val wakeWordEngine get() = this@VoiceService.wakeWordEngine
            override val chatHistory get() = chatHistoryManager
            override val callFlow get() = this@VoiceService.callFlow
            override val textFlow get() = this@VoiceService.textFlow
            override val permissions get() = this@VoiceService.permissions
            override val directiveLog get() = this@VoiceService.directiveLog
            override val convGen get() = this@VoiceService.convGen
            override val callHold get() = this@VoiceService.callHold
            override val voiceModeEnabled get() = this@VoiceService.voiceModeEnabled
            override fun closeFollowUpWindow() {
                conv.inFollowUp = false
                cueHandler.removeCallbacks(followUpNoSpeechRunnable)
                stopSttQuietly()
            }
            override fun beginResult(kind: String) = this@VoiceService.beginResult(kind)
            override fun speakLocal(text: String) = this@VoiceService.speakLocal(text)
            override fun speakLocal(text: String, isPrivate: Boolean) = this@VoiceService.speakLocal(text, isPrivate = isPrivate)
            override fun returnToWakeWordListening() = this@VoiceService.returnToWakeWordListening()
            override fun cancelWithTone() = this@VoiceService.cancelWithTone()
            override fun endConversation() { this@VoiceService.endConversation() }
        })
    }

    private val callHold: CallHold by lazy {
        CallHold(this, conv, cueHandler, object : CallHold.Host {
            override val tts get() = ttsEngine
            override val wakeWordEngine get() = this@VoiceService.wakeWordEngine
            override val chatHistory get() = chatHistoryManager
            override val held get() = this@VoiceService.held
            override val interruptions get() = this@VoiceService.interruptions
            override val blockedByCall: MutableList<String> get() = this@VoiceService.blockedByCall
            override val convGen get() = this@VoiceService.convGen
            override val voiceModeEnabled get() = this@VoiceService.voiceModeEnabled
            override fun dropQueuedDirectives(why: String) = this@VoiceService.dropQueuedDirectives(why)
            override fun returnToWakeWordListening() = this@VoiceService.returnToWakeWordListening()
            override fun dropPendingTurn() = this@VoiceService.dropPendingTurn()
            override fun stopProcessingTickLoop() = tick.stopProcessingTickLoop()
            override fun stopSttQuietly() = this@VoiceService.stopSttQuietly()
            override fun maybeAnnounce() = this@VoiceService.maybeAnnounce()
            override fun startFollowUpListening() = this@VoiceService.startFollowUpListening()
            override fun speakLocal(text: String) = this@VoiceService.speakLocal(text)
            override fun endConversation() { this@VoiceService.endConversation() }
        })
    }

    private val idleLink by lazy { IdleLinkHold(this, conv) { voiceModeEnabled } }

    private val sleepRunner: SleepTimerRunner by lazy {
        SleepTimerRunner(this, conv, cueHandler, object : SleepTimerRunner.Host {
            override val settings get() = settingsManager
            override val powerHolds get() = this@VoiceService.powerHolds
            override val voiceModeEnabled get() = this@VoiceService.voiceModeEnabled
            override fun applyVoiceMode(on: Boolean, why: String) = this@VoiceService.applyVoiceMode(on, why)
        })
    }

    private val held: HeldReply by lazy {
        HeldReply(this, conv, object : HeldReply.Host {
            override val settings get() = settingsManager
            override val tts get() = ttsEngine
            override val talkOverJudge get() = this@VoiceService.talkOverJudge
            override val foreground get() = this@VoiceService.foreground
            override fun abortPendingSttStart() = this@VoiceService.abortPendingSttStart()
            override fun stopSttQuietly() = this@VoiceService.stopSttQuietly()
            override fun startFollowUpListening() = this@VoiceService.startFollowUpListening()
            override fun armBargeIn(talkOver: Boolean) = bargeIn.armBargeIn(talkOver)
            override fun userLine(text: String) = this@VoiceService.userLine(text)
            override fun sayLocal(line: String) = this@VoiceService.sayLocal(line)
        })
    }

    /** Timers and reminders by voice; lends it the conversation state and speech. */
    private val timers by lazy {
        TimerVoice(this, cueHandler, conv, object : TimerVoice.Host {
            override val voiceModeOn get() = voiceModeEnabled
            override fun maybeAnnounce() = this@VoiceService.maybeAnnounce()
            override fun announceWait(replyFlowOpen: Boolean) = this@VoiceService.announceWait(replyFlowOpen)
            override fun appendAssistantMessage(text: String) { chatHistoryManager.appendAssistantMessage(text) }
            override fun speakLocal(text: String) = this@VoiceService.speakLocal(text)
            override fun startAnnouncement(line: String, opensMic: Boolean, delayMs: Long) =
                this@VoiceService.startAnnouncement(line, opensMic, delayMs = delayMs)
        })
    }

    /** Parking by voice; lends it the turn's speech, history and the held-work runner. */
    private val parking by lazy {
        app.wakelark.parking.ParkingVoice(this, location, conv, object : app.wakelark.parking.ParkingVoice.Host {
            override val settings get() = settingsManager
            override val workGen get() = this@VoiceService.workGen
            override val flowsIdle get() = textFlow.state == TextReplyFlow.State.IDLE && callFlow.state == CallFlow.State.IDLE
            override fun userLine(text: String) = this@VoiceService.userLine(text)
            override fun sayLocal(line: String, shown: String) = this@VoiceService.sayLocal(line, shown)
            override fun speakLocal(text: String) = this@VoiceService.speakLocal(text)
            override fun appendUserMessage(text: String, images: List<String>) { chatHistoryManager.appendUserMessage(text, images) }
            override fun appendAssistantMessage(text: String) { chatHistoryManager.appendAssistantMessage(text) }
            override fun launchWork(fallback: String, block: suspend (gen: Int) -> Unit) = this@VoiceService.launchWork(fallback, block)
            override fun addGrantedForegroundTypes() = foreground.addGrantedTypes()
            override fun shutter() = photos.shutter()
            override fun endConversation() { this@VoiceService.endConversation() }
            override fun navigateTo(destination: String, mode: NavigationCommand.Mode, label: String) = navigation.navigateTo(destination, mode, label)
        })
    }

    /** Settings by voice; lends it the turn's speech and the open-then-listen step. */
    private val settingsVoice by lazy {
        app.wakelark.settings.SettingsVoice(this, cueHandler, powerHolds, conv, object : app.wakelark.settings.SettingsVoice.Host {
            override val settings get() = settingsManager
            override fun beginResult(kind: String) = this@VoiceService.beginResult(kind)
            override fun userLine(text: String) = this@VoiceService.userLine(text)
            override fun sayLocal(line: String) = this@VoiceService.sayLocal(line)
            override fun refreshRuntimeSettings() = this@VoiceService.refreshRuntimeSettings()
            override fun sayThenOpen(line: String, locked: String, open: () -> Unit) = this@VoiceService.sayThenOpen(line, locked, open)
        })
    }

    /** Directions and nearby searches by voice; lends it the turn's speech and the end of the conversation. */
    private val navigation by lazy {
        app.wakelark.navigation.NavigationVoice(this, cueHandler, conv, object : app.wakelark.navigation.NavigationVoice.Host {
            override fun userLine(text: String) = this@VoiceService.userLine(text)
            override fun sayLocal(line: String) = this@VoiceService.sayLocal(line)
            override fun endConversation() { this@VoiceService.endConversation() }
        })
    }

    /** Screenshots by voice; lends it the turn's speech, its result line and the send. */
    private val screenshots by lazy {
        app.wakelark.screenshot.ScreenshotRunner(this, cueHandler, object : app.wakelark.screenshot.ScreenshotRunner.Host {
            override val settings get() = settingsManager
            override fun takeTurnLocally() = this@VoiceService.takeTurnLocally()
            override fun userLine(text: String) = this@VoiceService.userLine(text)
            override fun sayLocal(line: String) = this@VoiceService.sayLocal(line)
            override fun speakLocal(text: String) = this@VoiceService.speakLocal(text)
            override fun appendAssistantMessage(text: String) { chatHistoryManager.appendAssistantMessage(text) }
            override fun finishDirective(line: String, ok: Boolean) { directiveLog.finish(line, ok = ok) }
            override fun playStateCue(key: String, fallbackSound: String?) { this@VoiceService.playStateCue(key, fallbackSound) }
            override fun sendToAssistantAndSpeak(text: String) = this@VoiceService.sendToAssistantAndSpeak(text)
        })
    }

    /** Photos by voice; lends it the turn's speech, the send and the look helpers. */
    private val photos: app.wakelark.camera.PhotoRunner by lazy {
        app.wakelark.camera.PhotoRunner(this, cueHandler, permissions, foreground, conv, object : app.wakelark.camera.PhotoRunner.Host {
            override val settings get() = settingsManager
            override fun takeTurnLocally() = this@VoiceService.takeTurnLocally()
            override fun stopSttQuietly() = this@VoiceService.stopSttQuietly()
            override fun userLine(text: String) = this@VoiceService.userLine(text)
            override fun sayLocal(line: String, shown: String) = this@VoiceService.sayLocal(line, shown)
            override fun speakLocal(text: String) = this@VoiceService.speakLocal(text)
            override fun appendUserMessage(text: String, images: List<String>) { chatHistoryManager.appendUserMessage(text, images) }
            override fun appendAssistantMessage(text: String) { chatHistoryManager.appendAssistantMessage(text) }
            override fun finishDirective(line: String, ok: Boolean) { directiveLog.finish(line, ok = ok) }
            override fun playStateCue(key: String, fallbackSound: String?) { this@VoiceService.playStateCue(key, fallbackSound) }
            override fun sendToAssistantAndSpeak(text: String) = this@VoiceService.sendToAssistantAndSpeak(text)
            override fun runTargetLook(text: String) = look.runTargetLook(text)
            override suspend fun burstCueIn() = look.burstCueIn()
            override suspend fun burstCueOut() = look.burstCueOut()
            override fun jpeg(b: Bitmap) = look.jpeg(b)
        })
    }

    /** Watch mode; lends it the look helpers, the quiet check and unprompted speech. */
    private val watchMode: app.wakelark.camera.WatchRunner by lazy {
        app.wakelark.camera.WatchRunner(this, cueHandler, object : app.wakelark.camera.WatchRunner.Host {
            override val settings get() = settingsManager
            override val assistantApi get() = this@VoiceService.assistantApi
            override val lookBusy get() = lookQueue.busy
            override fun quiet() = watchIsQuiet()
            override fun openCameraMode(text: String, watch: Boolean) = look.openCameraMode(text, watch)
            override fun lookContext() = look.lookContext()
            override fun noteLookCost(json: String) = look.noteLookCost(json)
            override fun keepStill(bytes: ByteArray) = look.keepStill(bytes)
            override fun jpeg(b: Bitmap) = look.jpeg(b)
            override fun userLine(text: String) = this@VoiceService.userLine(text)
            override fun sayLocal(line: String) = this@VoiceService.sayLocal(line)
            override fun appendAssistantMessage(text: String) { chatHistoryManager.appendAssistantMessage(text) }
            override fun speakUnprompted(say: String) = this@VoiceService.speakUnprompted(say)
        })
    }

    /** Camera mode and looks; lends it the turn's speech, the listening state and the send. */
    private val look: app.wakelark.camera.LookRunner by lazy {
        app.wakelark.camera.LookRunner(this, cueHandler, permissions, cuePlayer, photos, watchMode, conv, object : app.wakelark.camera.LookRunner.Host {
            override val settings get() = settingsManager
            override val assistantApi get() = this@VoiceService.assistantApi
            override val chat get() = chatHistoryManager
            override fun takeTurnLocally() = this@VoiceService.takeTurnLocally()
            override fun stopSttQuietly() = this@VoiceService.stopSttQuietly()
            override fun onVoiceButton(source: String) = this@VoiceService.onVoiceButton(source)
            override fun flushUtterance() = this@VoiceService.flushUtterance()
            override fun returnToWakeWordListening() = this@VoiceService.returnToWakeWordListening()
            override fun userLine(text: String) = this@VoiceService.userLine(text)
            override fun sayLocal(line: String, shown: String) = this@VoiceService.sayLocal(line, shown)
            override fun speakLocal(text: String) = this@VoiceService.speakLocal(text)
            override fun playStateCue(key: String, fallbackSound: String?) = this@VoiceService.playStateCue(key, fallbackSound)
            override fun sendToAssistantAndSpeak(text: String) = this@VoiceService.sendToAssistantAndSpeak(text)
        })
    }

    /** Server alerts by voice; lends it the announce gate, the pending question and the listening state. */
    private val alertVoice: app.wakelark.alerts.AlertVoice by lazy {
        app.wakelark.alerts.AlertVoice(this, conv, object : app.wakelark.alerts.AlertVoice.Host {
            override val voiceModeEnabled get() = this@VoiceService.voiceModeEnabled
            override val convGen get() = this@VoiceService.convGen
            override fun announceWait() = this@VoiceService.announceWait()
            override fun waitForCallEnd() = this@VoiceService.waitForCallEnd()
            override fun onPrivateDevice(what: String) = this@VoiceService.onPrivateDevice(what)
            override fun speakLocal(text: String, isPrivate: Boolean) { this@VoiceService.speakLocal(text, isPrivate = isPrivate) }
            override fun startAnnouncement(line: String, opensMic: Boolean, isPrivate: Boolean, after: (() -> Unit)?) =
                this@VoiceService.startAnnouncement(line, opensMic = opensMic, isPrivate = isPrivate, after = after)
            override fun maybeAnnounce() = this@VoiceService.maybeAnnounce()
            override fun returnToWakeWordListening() = this@VoiceService.returnToWakeWordListening()
            override fun sayLocal(line: String) = this@VoiceService.sayLocal(line)
            override fun beginResult(kind: String) = this@VoiceService.beginResult(kind)
            override fun userLine(text: String) = this@VoiceService.userLine(text)
        })
    }

    private val bargeIn: BargeIn by lazy {
        BargeIn(this, conv, object : BargeIn.Host {
            override val settings get() = settingsManager
            override val wakeWordEngine get() = this@VoiceService.wakeWordEngine
            override val cueHandler get() = this@VoiceService.cueHandler
            override val talkOverJudge get() = this@VoiceService.talkOverJudge
            override fun onWakeWordDetected() = this@VoiceService.onWakeWordDetected()
            override fun onBargeIn(source: String, confirm: Boolean) = talkOver.onBargeIn(source, confirm)
            override fun onStopKeyword() = talkOver.onStopKeyword()
            override fun dropPendingTurn() = this@VoiceService.dropPendingTurn()
            override fun startFollowUpListening() = this@VoiceService.startFollowUpListening()
        })
    }

    private val talkOver: TalkOver by lazy {
        TalkOver(conv, object : TalkOver.Host {
            override val wakeWordEngine get() = this@VoiceService.wakeWordEngine
            override val tts get() = ttsEngine
            override val chatHistory get() = chatHistoryManager
            override val timers get() = this@VoiceService.timers
            override val talkOverJudge get() = this@VoiceService.talkOverJudge
            override val held get() = this@VoiceService.held
            override val bargeIn get() = this@VoiceService.bargeIn
            override var pendingMediaSend: OnceAction?
                get() = this@VoiceService.pendingMediaSend
                set(v) { this@VoiceService.pendingMediaSend = v }
            override fun pauseHeldReply(keepListening: Boolean) = this@VoiceService.pauseHeldReply(keepListening)
            override fun startFollowUpListening() = this@VoiceService.startFollowUpListening()
            override fun onUtterance(raw: String) = this@VoiceService.onUtterance(raw)
            override fun stopProcessingTickLoop() = tick.stopProcessingTickLoop()
        })
    }
}

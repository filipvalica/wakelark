package app.wakelark.service

import android.os.Handler
import app.wakelark.audio.CuePlayer
import app.wakelark.settings.SettingsManager
import app.wakelark.tts.AndroidTtsEngine
import app.wakelark.util.AppLogger

/**
 * While a reply is on its way: the soft thinking tick every two seconds, and once, if no reply text
 * has come after [SlowReplyCue.STILL_WORKING_MS], a short "still working" line (the rules are in [SlowReplyCue]).
 */
class ProcessingTick(private val conv: Conversation, private val cueHandler: Handler, private val host: Host) {

    /** Engines and settings are read on use: the service creates them in onCreate, after this helper may exist. */
    interface Host {
        val settings: SettingsManager
        val tts: AndroidTtsEngine
        val cuePlayer: CuePlayer
    }

    private val settingsManager get() = host.settings
    private val ttsEngine get() = host.tts
    private val cuePlayer get() = host.cuePlayer

    private var processingTickActive = false

    /**
     * [firstDelayMs]: when the first tick plays. A server turn passes the end of the "heard you"
     * tone ([SlowReplyCue.firstTickDelayMs]); a held local job (a location fix) keeps the old
     * one-second start so a fast one hears nothing.
     */
    fun startProcessingTickLoop(firstDelayMs: Long = 1_000L) {
        if (processingTickActive) return
        processingTickActive = true
        cueHandler.postDelayed(processingTickRunnable, firstDelayMs)
    }

    fun stopProcessingTickLoop() {
        processingTickActive = false
        cueHandler.removeCallbacks(processingTickRunnable)
        cueHandler.removeCallbacks(stillWorkingRunnable)
    }

    /** The filler phrases rotate, starting somewhere different each run. */
    private val stillWorkingRotation = SlowReplyCue.Rotation(java.util.concurrent.ThreadLocalRandom.current().nextInt(SlowReplyCue.STILL_WORKING_LINES.size))

    /**
     * No reply text after [SlowReplyCue.STILL_WORKING_MS]: say so once (LAT-1). Queued like a reply
     * sentence, which neither flushes nor marks the stream finished, so the end of this line does not
     * reopen the mic while the request is still out. The tick pauses for it (the TTS state
     * collector stops it at the first spoken word) and returns afterwards.
     */
    val stillWorkingRunnable = Runnable {
        val active = conv.streamingJob?.isActive == true && conv.isVoiceActive
        if (!SlowReplyCue.stillWorkingDue(active, conv.replyChunkSeen, conv.fillerSaid, conv.replyHeld)) return@Runnable
        conv.fillerSaid = true
        val line = SlowReplyCue.stillWorkingLine(settingsManager.getCueMode(), stillWorkingRotation)
        if (line == null) {
            // Tones: the tick keeps going and says it; Off: nothing.
            AppLogger.i(TAG, "No reply text after ${SlowReplyCue.STILL_WORKING_MS}ms — cue style ${settingsManager.getCueMode().stored}, no spoken line")
            return@Runnable
        }
        conv.fillerTickPending = true
        AppLogger.i(TAG, "No reply text after ${SlowReplyCue.STILL_WORKING_MS}ms — saying so once")
        stopProcessingTickLoop()
        ttsEngine.speakQueued(line)
    }

    /** The "Still working" line has been said and the reply has not started: the tick comes back. */
    fun resumeTickAfterFiller() {
        if (!conv.fillerTickPending) return
        conv.fillerTickPending = false
        if (!conv.replyChunkSeen && !conv.replyHeld && conv.streamingJob?.isActive == true) startProcessingTickLoop(SlowReplyCue.RESUME_TICK_MS)
    }

    private val processingTickRunnable = object : Runnable {
        override fun run() {
            if (!processingTickActive) {
                return
            }
            val tickSound = settingsManager.getTickSound()
            if (tickSound != "none") {
                cuePlayer.play(cuePlayer.resolve(tickSound), volume = SlowReplyCue.TICK_VOLUME, cueLabel = "thinking_tick($tickSound)")
            }
            cueHandler.postDelayed(this, 2_000L)
        }
    }

    companion object {
        private const val TAG = "VoiceService"
    }
}

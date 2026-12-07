package app.wakelark.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import app.wakelark.util.AppLogger

/**
 * Holds the Bluetooth headset mic for a whole conversation: from the wake word,
 * through every reply and follow-up window, until the app goes back to waiting for
 * the wake word.
 *
 * WHY: the STT engine used to start SCO at the top of every utterance and stop it at
 * the end, so the Galaxy Buds flipped between call profile (SCO) and media profile
 * (A2DP) several times per exchange. Holding one link for the conversation removes
 * that. While held, TTS and cues play on the voice-call stream so they go out over
 * the same link instead of forcing a switch back to A2DP.
 *
 * The legacy startBluetoothSco() link was still dropped by the system mid-sentence
 * (the communication device flipped to the earpiece while the user was
 * talking, splitting the sentence). On Android 12+ the hold now uses
 * setCommunicationDevice + MODE_IN_COMMUNICATION, and re-claims the Buds if anything
 * moves the communication device away while the conversation is live.
 */
object ConversationAudio {
    private const val TAG = "ConversationAudio"
    private const val MAX_RECLAIMS = 5

    @Volatile
    var holding: Boolean = false
        private set

    private var reclaims = 0

    /**
     * The call link was taken away while the app held it (earbuds out, link dropped). Return true when the app
     * stopped what it was saying and wants the link left alone (both earbuds out means pause, not
     * "claim them back and carry on").
     */
    @Volatile var onHeadsetLost: (() -> Boolean)? = null

    /**
     * The device's mic rule ([MicRule]) as the service sees it: false when the phone mic is chosen for the
     * connected device, so the conversation does not take the headset call link. Null (not set) means the device mic.
     */
    @Volatile var useDeviceMic: (() -> Boolean)? = null
    @Volatile private var warmThread: Thread? = null

    /**
     * Bluetooth audio paths go idle after a moment of silence, and the first few hundred
     * ms of the next sound are swallowed while the link wakes up: testers heard the start of
     * every cue and reply clipped on the Buds. While the conversation
     * holds the headset, stream digital silence on the voice-call path so it never idles.
     */
    private fun startKeepWarm() {
        if (warmThread != null) return
        val rate = 16000
        val minBuf = android.media.AudioTrack.getMinBufferSize(
            rate, android.media.AudioFormat.CHANNEL_OUT_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)
        val t = Thread {
            var track: android.media.AudioTrack? = null
            try {
                track = android.media.AudioTrack.Builder()
                    .setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        android.media.AudioFormat.Builder()
                            .setSampleRate(rate)
                            .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(android.media.AudioTrack.MODE_STREAM)
                    .build()
                val zeros = ByteArray(minBuf)
                track.play()
                AppLogger.i(TAG, "keep-warm silence started")
                while (holding && !Thread.currentThread().isInterrupted) {
                    if (track.write(zeros, 0, zeros.size) < 0) break
                }
            } catch (e: Exception) {
                AppLogger.e(TAG, "keep-warm silence failed", e)
            } finally {
                try { track?.stop(); track?.release() } catch (_: Exception) { }
                AppLogger.i(TAG, "keep-warm silence stopped")
            }
        }
        t.isDaemon = true
        t.name = "bt-keep-warm"
        warmThread = t
        t.start()
    }

    private fun stopKeepWarm() {
        warmThread?.interrupt()
        warmThread = null
    }
    private var listenerRegistered = false
    private val main = Handler(Looper.getMainLooper())

    fun acquire(context: Context, why: String = "the conversation") {
        cancelLinger()
        if (holding) return
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val btMic = try {
            am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        } catch (e: Exception) {
            AppLogger.e(TAG, "input device enumeration failed", e)
            null
        }
        if (btMic == null) {
            AppLogger.i(TAG, "no Bluetooth headset mic — using the phone mic")
            return
        }
        // The device's mic rule (MicRule) decides for the conversation recognizer as it does for wake listening.
        if (useDeviceMic?.invoke() == false) {
            AppLogger.i(TAG, "the phone mic is chosen for this device — not taking the headset mic")
            return
        }
        reclaims = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ensureListener(context, am)
            val claimed = claim(am)
            if (claimed != null) {
                holding = true
                startKeepWarm()
                // Name the device actually claimed, not the first input: with two headsets
                // these can differ (earbuds and car hands-free, for example).
                AppLogger.i(TAG, "holding Bluetooth mic (communication device) for $why: ${claimed.productName}")
                AppLogger.i(TAG, RouteChoice.explain(scoCandidates(am), claimed.productName.toString()))
                return
            }
            AppLogger.w(TAG, "setCommunicationDevice failed — falling back to legacy SCO")
        }
        try {
            @Suppress("DEPRECATION")
            am.startBluetoothSco()
            @Suppress("DEPRECATION")
            am.isBluetoothScoOn = true
            holding = true
            startKeepWarm()
            AppLogger.i(TAG, "holding Bluetooth mic (legacy SCO) for $why: ${btMic.productName}")
        } catch (e: Exception) {
            AppLogger.e(TAG, "startBluetoothSco failed — phone mic fallback", e)
        }
    }

    /** Claims the first Bluetooth headset Android offers; returns it, or null on failure. */
    private fun claim(am: AudioManager): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val target = am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            ?: return null
        val prevMode = am.mode
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        val ok = try { am.setCommunicationDevice(target) } catch (e: Exception) { am.mode = prevMode; throw e }
        if (!ok) am.mode = prevMode
        return if (ok) target else null
    }

    private fun scoCandidates(am: AudioManager): List<String> =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) emptyList()
        else try {
            am.availableCommunicationDevices
                .filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                .map { it.productName.toString() }
        } catch (_: Exception) {
            emptyList()
        }

    private fun ensureListener(context: Context, am: AudioManager) {
        if (listenerRegistered || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        listenerRegistered = true
        am.addOnCommunicationDeviceChangedListener(ContextCompat.getMainExecutor(context)) { dev ->
            onCommunicationDeviceChanged(context, am, dev)
        }
    }

    private fun onCommunicationDeviceChanged(context: Context, am: AudioManager, dev: AudioDeviceInfo?) {
        RouteSettle.mark(SystemClock.elapsedRealtime())
        if (!holding || dev?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return
        if (lingering) { dropLingeringLink(context); return }
        if (onHeadsetLost?.invoke() == true) { AppLogger.i(TAG, "Buds link lost while speaking — paused, not reclaiming"); return }
        if (reclaims >= MAX_RECLAIMS) {
            AppLogger.w(TAG, "Buds taken away again — reclaim limit ($MAX_RECLAIMS) reached, leaving it")
            return
        }
        reclaims++
        AppLogger.w(TAG, "Buds mic taken away mid-conversation (now ${dev?.type}) — reclaiming #$reclaims")
        main.postDelayed({
            if (holding) {
                val ok = try { claim(am) != null } catch (e: Exception) { AppLogger.e(TAG, "reclaim threw", e); false }
                if (!ok) {
                    AppLogger.w(TAG, "reclaim #$reclaims failed — releasing")
                    release(context, leaveMode = callOwnsMode(context), why = "reclaim failed")
                }
            }
        }, 200L)
    }

    /** The device dropped the link while it was only being kept after the conversation. */
    private fun dropLingeringLink(context: Context) {
        val heldFor = SystemClock.elapsedRealtime() - lingerSince
        if (LinkHold.refusedIdle(heldFor)) {
            idleRefused = true
            AppLogger.w(TAG, "Bluetooth voice link dropped by the device ${heldFor} ms after an idle take: idle wake stays on the phone mic until it connects again")
        } else {
            AppLogger.i(TAG, "Bluetooth voice link lost while kept after the conversation — letting go")
        }
        release(context, leaveMode = callOwnsMode(context), why = "the device dropped the link")
    }

    /**
     * [leaveMode]: give back the communication device but do not touch the audio mode. A phone call
     * that started while the app held the headset owns the mode, and setting it to normal could
     * cut the call's audio.
     *
     * [why] goes in the log line, so a release that leaves idle wake on the phone mic can be explained.
     */
    fun release(context: Context, leaveMode: Boolean = false, why: String = "conversation over") {
        cancelLinger()
        if (!holding) return
        holding = false
        stopKeepWarm()
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
                if (!leaveMode) am.mode = AudioManager.MODE_NORMAL
            }
            @Suppress("DEPRECATION")
            am.isBluetoothScoOn = false
            @Suppress("DEPRECATION")
            am.stopBluetoothSco()
            AppLogger.i(TAG, "released Bluetooth mic — $why")
        } catch (e: Exception) {
            AppLogger.e(TAG, "Bluetooth mic release failed", e)
        }
    }

    /** The device dropped an idle hold within [LinkHold.QUICK_DROP_MS]; cleared when a Bluetooth device connects or leaves. */
    @Volatile var idleRefused = false
    private var lingerSince = 0L

    /** The link is being kept for [LinkHold.LINGER_MS] after a conversation. */
    @Volatile var lingering = false
        private set
    private var lingerRunnable: Runnable? = null

    /** A call that began meanwhile owns the audio mode: hand back the device, leave the mode alone. */
    fun callOwnsMode(context: Context): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_RINGTONE
    }

    private fun cancelLinger() {
        lingerRunnable?.let { main.removeCallbacks(it) }
        lingerRunnable = null
        lingering = false
    }

    /**
     * The conversation is over. With [lingerMs] > 0 the Bluetooth voice link stays up that long ([LinkHold]), so the next
     * "Hey" does not meet a headset still reconnecting; a new [acquire] takes it over and cancels the countdown.
     * With 0 it is released now, as before.
     */
    fun releaseSoon(context: Context, lingerMs: Long) {
        // Never keep a link to a headset that has gone: the app would stay in call mode on
        // the earpiece after the headset left, and replies would be near silent until the app was reopened.
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null && LinkHold.stale(holding, scoPresent(am))) {
            AppLogger.i(TAG, "no headset mic left: releasing the Bluetooth voice link now")
            release(context, leaveMode = callOwnsMode(context), why = "no headset mic left"); return
        }
        AppLogger.i(TAG, LinkHold.logLine(lingerMs))
        if (lingerMs <= 0L || !holding) { release(context, why = "linger 0 (music or a call)"); return }
        cancelLinger()
        lingering = true
        lingerSince = SystemClock.elapsedRealtime()
        if (lingerMs == LinkHold.IDLE) return
        val r = Runnable { release(context, leaveMode = callOwnsMode(context), why = "linger over") }
        lingerRunnable = r
        main.postDelayed(r, lingerMs)
    }

    /** True when no headset link is wanted, or the held one is actually routed to the Buds. */
    fun linkReady(context: Context): Boolean {
        if (!holding) return true
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return true
        // Nothing to wait for once the headset has left; otherwise every wake waits the full
        // 2.5 s after the headset disconnects while the hold is still set.
        if (LinkHold.stale(holding, scoPresent(am))) return true
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.communicationDevice?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            } else {
                @Suppress("DEPRECATION")
                am.isBluetoothScoOn
            }
        } catch (_: Exception) {
            true
        }
    }

    /** True while a Bluetooth call-audio input (a headset mic) is connected. */
    fun scoPresent(am: AudioManager): Boolean = try {
        am.getDevices(AudioManager.GET_DEVICES_INPUTS).any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
    } catch (_: Exception) { true }

    /** Stream for TTS and cues: the voice-call stream while the headset link is held. */
    fun playbackStream(): Int = if (holding) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
}

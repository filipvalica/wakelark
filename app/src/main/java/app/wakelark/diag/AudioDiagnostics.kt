package app.wakelark.diag

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import app.wakelark.audio.HeadsetSwapTracker
import app.wakelark.util.AppLogger

/**
 * Hardware-level audio events, logged under tag "AudioDiag" so they land in the same
 * buffer as the app's own STT/TTS trace and ship to the server with it when diagnostics upload is on (DiagUploader).
 * The point is to tell "the Buds dropped / another app took the mic" apart from
 * "the app did something wrong", which is impossible to see from the headset.
 *
 * Logs: headset/mic devices appearing and disappearing, Bluetooth SCO link state,
 * audio mode changes, the active communication device, every app recording session
 * on the phone (count, source, whether OUR session is being silenced by another
 * app), and audio-focus losses.
 */
object AudioDiagnostics {
    private const val TAG = "AudioDiag"
    private var started = false

    /** Pass to requestAudioFocus so focus losses to other apps get logged. */
    val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        val what = when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> "GAIN"
            AudioManager.AUDIOFOCUS_LOSS -> "LOSS (another app took audio)"
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> "LOSS_TRANSIENT (another app took audio briefly)"
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> "LOSS_CAN_DUCK"
            else -> "change=$change"
        }
        AppLogger.i(TAG, "audio focus $what")
    }

    fun start(context: Context) {
        if (started) return
        started = true
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val main = Handler(Looper.getMainLooper())

        AppLogger.i(TAG, "start: ${Build.MANUFACTURER} ${Build.MODEL} Android ${Build.VERSION.RELEASE}; ${snapshot(am)}")

        // 2026-10-28 20:42:18: starting the car made the phone drop the earbuds and connect the
        // car's hands-free in under 500 ms; the user read it as the app switching. Say so in the log.
        val swaps = HeadsetSwapTracker()
        fun trackSwap(added: Boolean, d: AudioDeviceInfo) {
            if (d.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return
            swaps.onEvent(added, d.productName.toString(), SystemClock.elapsedRealtime())
                ?.let { AppLogger.i(TAG, it) }
        }
        am.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
                added.filter { it.isInteresting() }.forEach {
                    AppLogger.i(TAG, "device ADDED ${it.describe()}")
                    trackSwap(true, it)
                }
            }
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
                removed.filter { it.isInteresting() }.forEach {
                    AppLogger.w(TAG, "device REMOVED ${it.describe()}")
                    trackSwap(false, it)
                }
            }
        }, main)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            am.registerAudioRecordingCallback(object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                    val parts = configs.map { c ->
                        val silenced = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && c.isClientSilenced) " SILENCED" else ""
                        "src=${sourceName(c.clientAudioSource)} dev=${c.audioDevice?.describe() ?: "?"}$silenced"
                    }
                    AppLogger.i(TAG, "recording sessions on phone: ${configs.size} ${parts.joinToString("; ")}")
                }
            }, main)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.addOnModeChangedListener(ContextCompat.getMainExecutor(context)) { mode ->
                AppLogger.i(TAG, "audio mode -> ${modeName(mode)}")
            }
            am.addOnCommunicationDeviceChangedListener(ContextCompat.getMainExecutor(context)) { dev ->
                AppLogger.i(TAG, "communication device -> ${dev?.describe() ?: "none"}")
            }
        }

        val scoReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                val state = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -99)
                val prev = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_PREVIOUS_STATE, -99)
                AppLogger.i(TAG, "Bluetooth mic link (SCO) ${scoName(prev)} -> ${scoName(state)}")
                app.wakelark.audio.ScoLink.connected = state == AudioManager.SCO_AUDIO_STATE_CONNECTED
                if (app.wakelark.audio.ConversationAudio.holding) app.wakelark.audio.RouteSettle.mark(android.os.SystemClock.elapsedRealtime())
            }
        }
        ContextCompat.registerReceiver(
            context, scoReceiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED),
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    fun snapshot(am: AudioManager): String {
        val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS).filter { it.isInteresting() }.joinToString { it.describe() }
        val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.isInteresting() }.joinToString { it.describe() }
        @Suppress("DEPRECATION")
        return "mode=${modeName(am.mode)} scoOn=${am.isBluetoothScoOn} musicActive=${am.isMusicActive} inputs=[$inputs] outputs=[$outputs]"
    }

    private fun AudioDeviceInfo.isInteresting(): Boolean = type in setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET, 26 /* TYPE_BLE_HEADSET */, 27 /* TYPE_BLE_SPEAKER */
    )

    private fun AudioDeviceInfo.describe(): String {
        val t = when (type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BT-mic/call(SCO)"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BT-media(A2DP)"
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "phone-mic"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "phone-speaker"
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired"
            AudioDeviceInfo.TYPE_USB_HEADSET -> "usb-headset"
            26, 27 -> "BT-LE-audio"
            else -> "type$type"
        }
        return "$t:${productName}"
    }

    private fun modeName(m: Int) = when (m) {
        AudioManager.MODE_NORMAL -> "NORMAL"
        AudioManager.MODE_RINGTONE -> "RINGTONE"
        AudioManager.MODE_IN_CALL -> "IN_CALL"
        AudioManager.MODE_IN_COMMUNICATION -> "IN_COMMUNICATION (VoIP app active)"
        else -> "mode$m"
    }

    private fun scoName(s: Int) = when (s) {
        AudioManager.SCO_AUDIO_STATE_CONNECTED -> "CONNECTED"
        AudioManager.SCO_AUDIO_STATE_CONNECTING -> "CONNECTING"
        AudioManager.SCO_AUDIO_STATE_DISCONNECTED -> "DISCONNECTED"
        AudioManager.SCO_AUDIO_STATE_ERROR -> "ERROR"
        else -> "?"
    }

    private fun sourceName(s: Int) = when (s) {
        1 -> "MIC"; 6 -> "VOICE_RECOGNITION"; 7 -> "VOICE_COMMUNICATION"; 5 -> "CAMCORDER"
        9 -> "UNPROCESSED"; 1999 -> "HOTWORD"; else -> "src$s"
    }
}

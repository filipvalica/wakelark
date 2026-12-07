package app.wakelark.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.util.Log
import android.bluetooth.BluetoothDevice
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * HeadphoneDetector — real-time headphone plug/unplug detection.
 *
 * Exposes a Flow<HeadphoneState> that emits:
 *   Wired       — wired headphones connected
 *   Bluetooth   — any Bluetooth device connected (ACL events are not filtered to audio devices)
 *   Disconnected — no headphones
 *   Unknown     — initial state before first observation
 *
 * Uses two mechanisms:
 *   1. ACTION_HEADSET_PLUG (wired) — reliable for 3.5mm jack
 *   2. ACTION_ACL_CONNECTED / ACTION_ACL_DISCONNECTED (any Bluetooth device, not only headphones)
 */
class HeadphoneDetector(private val context: Context) {

    sealed class HeadphoneState {
        object Unknown : HeadphoneState()
        object Wired : HeadphoneState()
        object Bluetooth : HeadphoneState()
        object Disconnected : HeadphoneState()
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /**
     * Returns a cold Flow that emits HeadphoneState changes.
     * The BroadcastReceiver is registered when the flow is collected
     * and unregistered when collection stops (via awaitClose).
     */
    fun stateFlow(): Flow<HeadphoneState> = callbackFlow {
        // Emit current state immediately on collection
        trySend(currentState())

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    AudioManager.ACTION_HEADSET_PLUG -> {
                        val state = intent.getIntExtra("state", -1)
                        val isConnected = state == 1
                        trySend(if (isConnected) HeadphoneState.Wired else HeadphoneState.Disconnected)
                    }
                    BluetoothDevice.ACTION_ACL_CONNECTED -> {
                        trySend(HeadphoneState.Bluetooth)
                    }
                    BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                        // Only emit Disconnected if no wired headset either
                        if (!audioManager.isWiredHeadsetOn) {
                            trySend(HeadphoneState.Disconnected)
                        }
                    }
                }
            }
        }

        val filter = IntentFilter().apply {
            addAction(AudioManager.ACTION_HEADSET_PLUG)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }

        try {
            context.registerReceiver(receiver, filter)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register headphone receiver", e)
            close(e)
            return@callbackFlow
        }

        awaitClose {
            try {
                context.unregisterReceiver(receiver)
            } catch (e: Exception) {
                Log.w(TAG, "Receiver already unregistered", e)
            }
        }
    }

    /** Returns current headphone state without needing a Flow collector. */
    fun currentState(): HeadphoneState {
        return when {
            audioManager.isWiredHeadsetOn -> HeadphoneState.Wired
            audioManager.isBluetoothA2dpOn -> HeadphoneState.Bluetooth
            else -> HeadphoneState.Disconnected
        }
    }

    companion object {
        private const val TAG = "HeadphoneDetector"
    }
}

package app.wakelark.button

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.core.content.ContextCompat
import app.wakelark.service.VoiceService
import app.wakelark.settings.SettingsManager

/**
 * Invisible: takes the voice-button press (see [VoiceButton]), tells VoiceService to start
 * listening, and closes. It shows over the lock screen so a press works with the phone in a
 * pocket; nothing is unlocked and no screen is shown.
 */
class VoiceButtonActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startListeningFromButton(intent)
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        startListeningFromButton(intent)
        finish()
    }

    private fun startListeningFromButton(intent: Intent?) {
        val action = intent?.action ?: return
        val from = referrer?.host ?: "unknown"
        if (!VoiceButton.record(action, from)) return
        if (!SettingsManager.getInstance(this).isVoiceButton()) {
            app.wakelark.util.AppLogger.i("VoiceButton", "button press ignored: turned off in Settings")
            return
        }
        val start = Intent(this, VoiceService::class.java).apply {
            this.action = VoiceService.ACTION_VOICE_BUTTON
            putExtra(VoiceService.EXTRA_BUTTON_SOURCE, VoiceButton.short(action))
        }
        try { ContextCompat.startForegroundService(this, start) } catch (e: Exception) {
            app.wakelark.util.AppLogger.e("VoiceButton", "could not reach the voice service", e)
        }
    }
}

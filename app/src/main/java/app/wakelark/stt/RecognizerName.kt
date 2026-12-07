package app.wakelark.stt

import android.content.Context
import android.provider.Settings

/**
 * Which speech recognizer the phone's default voice input is, named for Settings, Diagnostics
 * (v54: the app only ever said "the phone's default"). [describe] is pure so the wording is tested;
 * [current] reads the phone's setting and the installed app's label.
 */
object RecognizerName {
    /** "Speech recognizer: Speech Recognition and Synthesis" or "Speech recognizer: phone default" when it cannot be read. */
    fun describe(flatComponent: String?, appLabel: (String) -> String?): String {
        val pkg = flatComponent?.takeIf { it.isNotBlank() }?.substringBefore('/')?.trim()?.takeIf { it.isNotEmpty() }
        val label = pkg?.let { appLabel(it) }?.trim()?.takeIf { it.isNotEmpty() }
        return "Speech recognizer: " + (label ?: pkg ?: "phone default")
    }

    fun current(context: Context): String = try {
        val flat = Settings.Secure.getString(context.contentResolver, "voice_recognition_service")
        describe(flat) { pkg ->
            try { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { null }
        }
    } catch (_: Exception) { describe(null) { null } }
}

package app.wakelark.button

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import app.wakelark.util.AppLogger

/**
 * The earbud, headset or car voice button. Android sends that press to the phone's voice
 * assistant in one of three ways, depending on the device:
 *  - a Bluetooth headset or car asking for voice recognition (HFP) -> ACTION_VOICE_COMMAND;
 *  - a long press of a wired or Bluetooth headset's call button -> VOICE_SEARCH_HANDS_FREE
 *    when locked, and through the default assistant otherwise;
 *  - earbuds whose touch-and-hold is set to "voice assistant" -> the default digital
 *    assistant app, ACTION_ASSIST.
 * [VoiceButtonActivity] takes all three. Which one a given headset sends is not knowable in
 * advance, so Settings has a test that shows what arrived, or names the missing setup step.
 * Play and pause taps are media keys and never come here: music controls are untouched.
 */
object VoiceButton {
    private const val TAG = "VoiceButton"
    const val TEST_MS = 10_000L

    data class Event(val atMs: Long, val wallMs: Long, val action: String, val from: String)

    @Volatile var last: Event? = null
        private set
    @Volatile private var testUntil = 0L

    fun startTest() { testUntil = SystemClock.elapsedRealtime() + TEST_MS }
    fun stopTest() { testUntil = 0L }
    fun testing() = SystemClock.elapsedRealtime() < testUntil

    /** Records a press; true when it should start the assistant (false while the Settings test runs). */
    fun record(action: String, from: String): Boolean {
        val e = Event(SystemClock.elapsedRealtime(), System.currentTimeMillis(), short(action), from)
        last = e
        val test = testing()
        AppLogger.i(TAG, "button press: ${e.action} from $from${if (test) " (Settings test)" else ""}")
        if (test) testUntil = 0L
        return !test
    }

    fun short(action: String) = when (action) {
        Intent.ACTION_VOICE_COMMAND -> "voice command"
        Intent.ACTION_ASSIST -> "assistant"
        "android.speech.action.VOICE_SEARCH_HANDS_FREE" -> "hands-free voice search"
        else -> action.substringAfterLast('.')
    }

    /** Whether this app is the phone's digital assistant app. */
    fun isAssistant(context: Context): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        else defaultFor(context, Intent.ACTION_ASSIST) == context.packageName
    } catch (e: Exception) { false }

    /** The package Android would open for [action] now, or null when it would ask. */
    fun defaultFor(context: Context, action: String): String? = try {
        context.packageManager.resolveActivity(Intent(action), PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName?.takeIf { it != "android" }
    } catch (e: Exception) { null }

    fun label(context: Context, pkg: String?): String = pkg?.let {
        try { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(it, 0)).toString() } catch (_: Exception) { it }
    } ?: "a chooser"

    /** One line for the log at start: who gets each kind of button press. */
    fun describeRoutes(context: Context): String {
        val me = context.packageName
        fun who(a: String) = defaultFor(context, a).let { if (it == me) "Wakelark" else label(context, it) }
        return "assistant app=${if (isAssistant(context)) "Wakelark" else "not Wakelark"}, voice command->${who(Intent.ACTION_VOICE_COMMAND)}, " +
            "hands-free search->${who("android.speech.action.VOICE_SEARCH_HANDS_FREE")}"
    }
}

package app.wakelark.navigation

import app.wakelark.service.Conversation
import android.content.Context
import android.os.Handler
import app.wakelark.location.SpokenPlace
import app.wakelark.util.AppLogger

/**
 * Directions and "nearest X" by voice: the line is said first, then Maps opens once the
 * conversation has let go of the audio (or a tap notification when Android will not open a screen now).
 */
class NavigationVoice(private val context: Context, private val handler: Handler, private val conv: Conversation, private val host: Host) {
    interface Host {
        fun userLine(text: String)
        fun sayLocal(line: String)
        fun endConversation()
    }

    /** "Nearest gas station" with Share my location off: a Maps search around the phone, nothing sent anywhere. */
    fun runNearby(text: String, cmd: NearbyCommand) {
        AppLogger.i(TAG, "Nearby search (${cmd.what.length} chars)")
        host.userLine(text)
        val label = "${cmd.what} nearby"
        val intent = MapsLauncher.searchIntentFor(context, cmd.what)
        if (intent == null) { host.sayLocal("I couldn't find a maps app or a browser on this phone."); return }
        // A place in the words ("gas station in Austin, Texas") is searched as said, not "near you".
        val spokenPlace = SpokenPlace.extract(text)?.takeIf { it != SpokenPlace.HOME }
        val line = NearbyCommand.lineFor(cmd.what, spokenPlace != null)
        if (ActivityStarter.canOpenNow(context)) {
            conv.afterSpeaking = {
                host.endConversation()
                handler.postDelayed({
                    when (MapsLauncher.open(context, intent, "search", label)) {
                        MapsLauncher.Outcome.NOTIFIED -> host.sayLocal("Tap the notification to see the results.")
                        MapsLauncher.Outcome.NOTHING -> host.sayLocal("I couldn't open Maps. Try again when you stop.")
                        else -> Unit
                    }
                }, 300L)
            }
            host.sayLocal(line)
            return
        }
        val outcome = MapsLauncher.open(context, intent, "search", label)
        conv.afterSpeaking = { host.endConversation() }
        host.sayLocal(when (outcome) {
            MapsLauncher.Outcome.OPENED -> line
            MapsLauncher.Outcome.OPENED_AND_NOTIFIED -> "$line If nothing opens, tap the notification."
            MapsLauncher.Outcome.NOTIFIED -> "The search is ready. Tap the notification to open it."
            MapsLauncher.Outcome.NOTHING -> "I couldn't open Maps. Try again when you stop."
        })
    }

    fun runNavigation(text: String, cmd: NavigationCommand) {
        AppLogger.i(TAG, "Navigation: ${cmd.mode} (${cmd.place.length} chars)")
        host.userLine(text)
        // A full street address goes to Maps whole, but only the name is spoken ("navigate to Shell, 12 Main St, ...").
        val label = if (cmd.place.split(' ').size > 6) text.substringAfter(" to ", text).substringBefore(',').trim().ifEmpty { cmd.place } else cmd.place
        navigateTo(cmd.place, cmd.mode, label)
    }

    /**
     * Speak first, then open Maps once the conversation has let go of the audio, so its first
     * instruction is not talked over. When Android will not let the app open a screen now
     * (MapsLauncher), the notification goes up at once and the line says to tap it.
     */
    fun navigateTo(destination: String, mode: NavigationCommand.Mode, label: String) {
        if (MapsLauncher.intentFor(context, destination, mode) == null) {
            host.sayLocal("I couldn't find a maps app or a browser on this phone.")
            return
        }
        val to = if (label == "home") "home" else "to $label"
        if (ActivityStarter.canOpenNow(context)) {
            // The hook first: if speech fails at once, onSpeakingDone must already find it.
            conv.afterSpeaking = {
                host.endConversation()
                handler.postDelayed({
                    // The app may have left the screen between the line and now.
                    when (MapsLauncher.start(context, destination, mode, label)) {
                        MapsLauncher.Outcome.NOTIFIED -> host.sayLocal("Tap the notification to start the directions.")
                        MapsLauncher.Outcome.NOTHING -> host.sayLocal("I couldn't open Maps. Try again when you stop.")
                        else -> Unit
                    }
                }, 300L)
            }
            host.sayLocal("${mode.spoken} $to.")
            return
        }
        val outcome = MapsLauncher.start(context, destination, mode, label)
        conv.afterSpeaking = { host.endConversation() }
        host.sayLocal(when (outcome) {
            MapsLauncher.Outcome.OPENED -> "${mode.spoken} $to."
            MapsLauncher.Outcome.OPENED_AND_NOTIFIED -> "${mode.spoken} $to. If nothing opens, tap the notification."
            MapsLauncher.Outcome.NOTIFIED -> "Directions $to are ready. Tap the notification to start."
            MapsLauncher.Outcome.NOTHING -> "I couldn't open Maps. Try again when you stop."
        })
    }

    private companion object { const val TAG = "VoiceService" }
}

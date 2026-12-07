package app.wakelark.setup

/**
 * Permissions asked the first time a command needs them, instead of in the guided setup
 * (v46, audit rank 9). The reason is shown at the moment it matters ("call Sam" needs the
 * contacts), which is when a yes is easiest to give. Pure decisions, so the rules are tested:
 * what to do with a feature, and how to reach the user.
 *
 * Android stops showing its dialog after two refusals, and a dismissed first dialog looks
 * the same as a refusal (see [AppPermissions.refusedFor]), so the app's own settings page is
 * offered only after the second.
 */
object JustInTime {
    enum class Feature(val prefKey: String) { CAMERA("jit_camera"), CONTACTS("jit_contacts"), CALL("jit_call"), SMS("jit_sms"), LOCATION("jit_location"), CALENDAR("jit_calendar") }

    enum class Action {
        /** Already allowed: nothing to ask. */
        NONE,
        /** Show the reason and Android's dialog. */
        ASK,
        /** Android will not ask again: say where the setting is. */
        SETTINGS,
    }

    /** How the request reaches the user: a screen now, or a notification to tap (Android refuses a screen from the background). */
    enum class Delivery { SCREEN, NOTIFICATION }

    fun decide(granted: Boolean, timesRefused: Int): Action = when {
        granted -> Action.NONE
        AppPermissions.refusedFor(timesRefused) -> Action.SETTINGS
        else -> Action.ASK
    }

    /** What happened to the question, for the refusal counter. */
    enum class Outcome { ALLOWED, ANDROID_REFUSED, NOT_NOW }

    /**
     * The refusal count after a question. Only Android's own dialog, answered with a no, counts
     * toward "Android will not ask again"; our "Not now" never showed Android's dialog, so it
     * only declines this time. A yes starts the count over (a later revoke is a fresh start).
     */
    fun refusalsAfter(count: Int, outcome: Outcome): Int = when (outcome) {
        Outcome.ALLOWED -> 0
        Outcome.ANDROID_REFUSED -> count + 1
        Outcome.NOT_NOW -> count
    }

    /** Our question is shown again after a restart (rotation, dark mode) unless Android's dialog was already launched. */
    fun showQuestion(androidDialogLaunched: Boolean): Boolean = !androidDialogLaunched

    fun delivery(canOpenScreenNow: Boolean): Delivery = if (canOpenScreenNow) Delivery.SCREEN else Delivery.NOTIFICATION
}

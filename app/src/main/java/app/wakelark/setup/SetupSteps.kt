package app.wakelark.setup

/**
 * The guided setup's steps, in order (setup/SetupActivity.kt). Pure, so which steps show,
 * which are done and which hold the user back are tested rather than spread over click
 * handlers.
 *
 * Why a guided setup: the app is going to be released, and until now a new
 * install got a snackbar pointing at Settings plus a stack of system permission dialogs with
 * no reason given. Settings is a long page built for tuning, not for a first run. Here each
 * step says in one line why it is needed, and only the two the app cannot work without (the
 * server and the microphone) cannot be skipped.
 *
 * Trimmed from 13 steps to 8. The name moved onto the wake test page, the
 * notification and battery asks share a page, and the camera, calls and location are no
 * longer asked here at all: they are asked the first time a command needs them
 * (setup/JustInTime.kt, shown by setup/PermissionPromptActivity.kt), with the reason, at the moment it matters. The final
 * "listen from now on" switch is gone: the microphone is required, so listening is simply on.
 */
enum class SetupStep(val required: Boolean = false) {
    WELCOME,
    SERVER(required = true),
    MICROPHONE(required = true),
    /** Notifications and the battery exemption on one page. */
    BACKGROUND,
    TEXTS,
    ASSISTANT,
    /** The wake test, with the assistant's name just above it (the phrase being tested is "Hey <name>"). */
    WAKE_TEST,
    DONE;

    /** Information pages have nothing to skip: their forward button is always Next. */
    val skippable: Boolean get() = !required && this != WELCOME && this != DONE
}

/** What the phone and the form say right now. Read again on every resume (system settings may have changed it). */
data class SetupStatus(
    /** The address typed into the server step resolves to a URL (SettingsManager.resolveBaseUrl). */
    val serverAddressValid: Boolean = false,
    /** "Test connection" passed for the address now in the field. */
    val serverTested: Boolean = false,
    /** The name field is blank or a valid name (settings/AssistantName.clean). */
    val nameValid: Boolean = true,
    val micGranted: Boolean = false,
    /** POST_NOTIFICATIONS exists from Android 13; below that the page shows the battery ask only. */
    val notificationsApply: Boolean = true,
    val notificationsGranted: Boolean = false,
    /** Notification listener access: reading and replying to messages. */
    val listenerAccess: Boolean = false,
    val smsGranted: Boolean = false,
    val batteryExempt: Boolean = false,
    val isAssistant: Boolean = false,
    val wakeHeard: Boolean = false,
)

object SetupFlow {
    /** The steps this phone shows, in order. */
    fun steps(s: SetupStatus): List<SetupStep> = SetupStep.entries.filter { applies(it, s) }

    /** Every step shows on every phone now; kept so a step can be left out again without touching the callers. */
    @Suppress("UNUSED_PARAMETER")
    fun applies(step: SetupStep, s: SetupStatus): Boolean = true

    /**
     * Finishing setup turns always-on listening on only for a fresh first run. Running it again
     * from Settings, or finishing it on an install that predates v46, leaves the choice alone:
     * the voice button works with it off, and the mic going live is a privacy and battery change.
     */
    fun turnsListeningOn(setupDoneBefore: Boolean, upgradedInstall: Boolean): Boolean = !setupDoneBefore && !upgradedInstall

    /** The step's job is finished; an optional step that is not done shows Skip instead of Next. */
    fun isDone(step: SetupStep, s: SetupStatus): Boolean = when (step) {
        SetupStep.WELCOME -> true
        SetupStep.SERVER -> s.serverAddressValid
        SetupStep.MICROPHONE -> s.micGranted
        // Both asks done; where Android has no notification permission only the battery one is left.
        SetupStep.BACKGROUND -> (!s.notificationsApply || s.notificationsGranted) && s.batteryExempt
        // Both halves: reading and replying needs the listener, a new text needs SMS.
        SetupStep.TEXTS -> s.listenerAccess && s.smsGranted
        SetupStep.ASSISTANT -> s.isAssistant
        SetupStep.WAKE_TEST -> s.wakeHeard
        SetupStep.DONE -> false
    }

    /**
     * The forward button is disabled. A required step holds until it is done; the wake test
     * page holds while the name field has something that is not a name, so a typo is fixed or
     * cleared rather than silently dropped.
     */
    fun blocked(step: SetupStep, s: SetupStatus): Boolean = when {
        step.required -> !isDone(step, s)
        step == SetupStep.WAKE_TEST -> !s.nameValid
        else -> false
    }

    /**
     * Going on from the server step with an address that never passed "Test connection" asks
     * first: a server that is down or a phone off Tailscale is common at setup time, so it is
     * allowed, but not by accident.
     */
    fun confirmBeforeLeaving(step: SetupStep, s: SetupStatus): Boolean =
        step == SetupStep.SERVER && s.serverAddressValid && !s.serverTested

    /** The wake test needs the microphone; null when the step can run. */
    fun waitingOn(step: SetupStep, s: SetupStatus): SetupStep? =
        if (step == SetupStep.WAKE_TEST && !s.micGranted) SetupStep.MICROPHONE else null

    /** "Skip" for an optional step that is not done, otherwise "Next" ("Finish" on the last page is the activity's). */
    fun forwardIsSkip(step: SetupStep, s: SetupStatus): Boolean = step.skippable && !isDone(step, s)

    fun next(current: SetupStep, s: SetupStatus): SetupStep? {
        val list = steps(s)
        val i = list.indexOf(current)
        if (i < 0) return list.firstOrNull { it.ordinal > current.ordinal }
        return list.getOrNull(i + 1)
    }

    fun previous(current: SetupStep, s: SetupStatus): SetupStep? {
        val list = steps(s)
        val i = list.indexOf(current)
        if (i < 0) return list.lastOrNull { it.ordinal < current.ordinal }
        return list.getOrNull(i - 1)
    }

    /** 1-based position and count, for "Step 3 of 8". */
    fun position(current: SetupStep, s: SetupStatus): Pair<Int, Int> {
        val list = steps(s)
        return (list.indexOf(current) + 1).coerceAtLeast(1) to list.size
    }

    /** Required steps still undone: Finish sends the user back to the first (a permission can be revoked mid-setup). */
    fun missingRequired(s: SetupStatus): List<SetupStep> = steps(s).filter { it.required && !isDone(it, s) }
}

object SetupGate {
    /**
     * MainActivity opens setup on its own only when setup never finished and no server address
     * was ever saved. "Saved" means the stored setting, not BuildConfig's default from
     * local.properties: a personal build carries its server address as that default, and its
     * reinstall (prefs wiped, for example after a package rename) still needs the permissions
     * walked through. The default is shown prefilled instead. An existing install that saved an
     * address keeps going straight to the chat; one that relied on the default alone sees setup
     * once, prefilled (decided 2026-10-29: a one-time cost, and it gets the permissions asked in
     * order rather than as a stack of system dialogs).
     */
    fun shouldLaunch(setupDone: Boolean, storedServerAddress: String): Boolean =
        !setupDone && storedServerAddress.isBlank()
}

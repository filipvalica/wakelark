package app.wakelark.wakeword

/**
 * Everything that decides which wake listener runs and how it is built. The service rebuilds
 * the listener when any of it changes. Until 2026-10-29 it compared the inputs one by one and
 * left out the assistant name, which also picks the engine: "Hey Max" typed as the phrase
 * while the assistant still had the default name is on Google speech recognition (the
 * on-device model spells only "hey <name>"); renaming to Max leaves the phrase unchanged, so
 * the old engine stayed while Settings showed on-device. [onDevice] is the resolved choice, so any future
 * input to [KwsWakeWordEngine.supports] that flips the engine also triggers a rebuild.
 */
data class WakeListenerSetup(
    val model: String,
    val phrase: String,
    val sensitivity: Float,
    val onDeviceSwitch: Boolean,
    val filter: Boolean,
    val assistantName: String,
    /** On-device keyword model (true) or Google speech recognition (false). */
    val onDevice: Boolean,
) {
    companion object {
        /** [supports] is [KwsWakeWordEngine.supports] in the app: whether the on-device model can spot this phrase for this name. */
        fun of(
            model: String, phrase: String, sensitivity: Float, onDeviceSwitch: Boolean, filter: Boolean,
            assistantName: String, supports: (phrase: String, name: String) -> Boolean,
        ) = WakeListenerSetup(model, phrase, sensitivity, onDeviceSwitch, filter, assistantName,
            onDevice = onDeviceSwitch && supports(phrase, assistantName))

        /** Rebuild when nothing runs yet or anything above changed; a Settings save that changed none of it keeps the listener. */
        fun needsRebuild(running: WakeListenerSetup?, wanted: WakeListenerSetup) = running != wanted
    }
}

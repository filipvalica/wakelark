package app.wakelark.wakeword

/**
 * A listener for the wake phrase. The voice service and the Settings wake test use it through this
 * interface, so either kind of listener can be used in their place.
 */
interface WakeWordEngine {
    /**
     * Starts listening. Calls [onWakeWordDetected] when the wake phrase is heard, and [onError] with a
     * short reason when it cannot listen. Callers must not assume the callbacks come on the main thread.
     * After a detection, calling this again must start a new listen.
     */
    fun startListening(onWakeWordDetected: () -> Unit, onError: (String) -> Unit)
    /** Stops listening. The engine can be started again with [startListening]. */
    fun stop()
    /** Stops listening and frees the microphone and other resources. The engine is not used after this. */
    fun release()
    /** True while the engine is listening for the wake phrase. */
    val isListening: Boolean
    /** Pause wake word detection while TTS is speaking, so the assistant's own voice and chimes do not wake it. */
    fun pauseForTts()
    /** Resume wake word detection after TTS finishes. */
    fun resumeFromTts()
}

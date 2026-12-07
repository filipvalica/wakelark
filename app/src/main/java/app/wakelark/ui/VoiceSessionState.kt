package app.wakelark.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the voice session is doing now, held once per process. It is changed through the set functions
 * and read through the StateFlows, so a screen that opens late still sees the current value.
 */
object VoiceSessionState {
    /**
     * Idle: no turn running. Listening: taking a request. Processing: waiting for the reply.
     * Speaking: the reply is read aloud. Error: the turn failed, and [Error.message] says why.
     */
    sealed class State {
        object Idle : State()
        object Listening : State()
        object Processing : State()
        object Speaking : State()
        data class Error(val message: String) : State()
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** The reply of a typed turn as it streams in (directives stripped); the screen shows it after the history until the finished reply lands there. */
    private val _partialReply = MutableStateFlow("")
    val partialReply: StateFlow<String> = _partialReply.asStateFlow()

    /** Counts the times the service turned voice mode off by itself (the Sleep timer), so an open main screen shows it at once. */
    private val _voiceModeOffCount = MutableStateFlow(0)
    val voiceModeOffCount: StateFlow<Int> = _voiceModeOffCount.asStateFlow()
    fun voiceModeTurnedOff() { _voiceModeOffCount.value += 1 }

    fun setPartialReply(text: String) { _partialReply.value = text }

    fun clearPartialReply() { _partialReply.value = "" }

    fun setIdle() {
        _state.value = State.Idle
    }

    fun setListening() {
        _state.value = State.Listening
    }

    fun setProcessing() {
        _state.value = State.Processing
    }

    fun setSpeaking() {
        _state.value = State.Speaking
    }

    fun setError(message: String) {
        _state.value = State.Error(message)
    }
}

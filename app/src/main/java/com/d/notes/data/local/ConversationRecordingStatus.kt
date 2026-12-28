package com.d.notes.data.local

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Live state of conversation recording, shared between the foreground service and the UI (both run
 * in the same process). Lets the dashboard show whether the app is listening, recording, or
 * uploading, and how many segments it captured this session.
 */
object ConversationRecordingStatus {

    enum class Phase { OFF, LISTENING, RECORDING }

    data class State(
        val phase: Phase = Phase.OFF,
        /** Segments recorded since the service last started. */
        val recordedThisSession: Int = 0,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun setPhase(phase: Phase) = _state.update { it.copy(phase = phase) }

    fun incrementRecorded() = _state.update {
        it.copy(recordedThisSession = it.recordedThisSession + 1)
    }

    fun onStarted() {
        _state.value = State(phase = Phase.LISTENING)
    }

    fun onStopped() = _state.update { it.copy(phase = Phase.OFF) }
}

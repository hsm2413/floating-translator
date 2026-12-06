package com.hsm.floatingtranslator.util

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared state between [com.hsm.floatingtranslator.TranslatorAccessibilityService] and the
 * setup screen, so the Activity can show the right button without binding to the service.
 */
object TranslatorStatus {

    data class State(
        /** The accessibility service is connected and running right now. */
        val serviceConnected: Boolean = false,
        /** The floating control is on screen. */
        val floatingVisible: Boolean = false,
        /** Real-time automatic translation is on. */
        val realtimeEnabled: Boolean = false
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    internal fun update(
        connected: Boolean = _state.value.serviceConnected,
        floating: Boolean = _state.value.floatingVisible,
        realtime: Boolean = _state.value.realtimeEnabled
    ) {
        val next = State(connected, floating, realtime)
        if (next != _state.value) _state.value = next
    }
}

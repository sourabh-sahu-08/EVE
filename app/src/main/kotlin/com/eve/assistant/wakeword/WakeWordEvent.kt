package com.eve.assistant.wakeword

/**
 * Events emitted by the wake word engine / service to observers (ViewModels, VoiceSessionManager).
 */
sealed interface WakeWordEvent {
    /** "Hey Eve" phrase was detected. */
    data object Detected : WakeWordEvent

    /** Service started and listening successfully. */
    data object Started : WakeWordEvent

    /** Service stopped cleanly. */
    data object Stopped : WakeWordEvent

    /** Non-fatal mic level update (RMS, 0–1 range) for UI feedback. */
    data class MicLevelChanged(val rms: Float) : WakeWordEvent

    /** Recoverable error encountered — includes human-readable message. */
    data class Error(val message: String) : WakeWordEvent

    /** Wake-word engine/model is unavailable; do not auto-retry. */
    data class Unavailable(val reason: String) : WakeWordEvent
}

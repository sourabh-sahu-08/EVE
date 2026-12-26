package com.eve.assistant.wakeword

/**
 * Lifecycle states of the wake word engine foreground service.
 */
enum class WakeWordState {
    /** Service not running, wake word detection inactive. */
    IDLE,
    /** Service is starting / initialising the ML engine. */
    STARTING,
    /** AudioRecord is running, model is inferring frame-by-frame. */
    LISTENING,
    /** "Hey Eve" was just detected — speech recognition is taking over. */
    DETECTED,
    /** TTS is speaking — mic is released to avoid feedback. Detection resumes after. */
    PAUSED,
    /** Recoverable error (permission denied, temporary mic unavailability, etc.). */
    ERROR,
    /** Wake-word model or native runtime is incompatible/unavailable; manual voice still works. */
    UNAVAILABLE,
}

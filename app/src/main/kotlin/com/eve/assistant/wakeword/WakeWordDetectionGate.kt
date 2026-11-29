package com.eve.assistant.wakeword

/**
 * Pure-Kotlin threshold and debounce gate for wake-word confidence outputs.
 * Prevents spurious low-confidence triggers and rapid double-triggers within [debounceMs].
 */
class WakeWordDetectionGate(
    val minConfidenceThreshold: Float = 0.25f,
    val debounceMs: Long = 2_000L,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private var lastTriggerMs: Long = Long.MIN_VALUE

    /**
     * Evaluates a raw engine confidence score in [0, 1].
     * Returns true only when [confidence] >= [minConfidenceThreshold] and at least [debounceMs]
     * milliseconds have elapsed since the previous accepted detection.
     */
    fun evaluate(confidence: Float): Boolean {
        if (confidence < minConfidenceThreshold) return false
        val now = clockMs()
        if (lastTriggerMs != Long.MIN_VALUE && (now - lastTriggerMs) < debounceMs) {
            return false
        }
        lastTriggerMs = now
        return true
    }

    fun reset() {
        lastTriggerMs = Long.MIN_VALUE
    }
}

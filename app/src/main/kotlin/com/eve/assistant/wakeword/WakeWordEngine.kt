package com.eve.assistant.wakeword

import android.content.Context

/**
 * Abstraction over the ML-based wake word detection engine.
 * Implementations feed Float32 audio samples and return a confidence score.
 */
interface WakeWordEngine {

    /**
     * Load model assets and prepare the engine for processing.
     * Must be called once before [processAudioChunk].
     * @throws Exception if model files are missing or corrupt.
     */
    fun initialize(context: Context)

    /**
     * Feed a chunk of 16 kHz mono Float32 PCM audio to the engine.
     * @return 1.0f if the wake word was detected in this chunk; 0.0f otherwise.
     *         The caller should debounce rapid successive detections.
     */
    fun processAudioChunk(samples: FloatArray): Float

    /**
     * Reset internal stream state without reinitialising the model.
     * Call after a detection so the next phrase starts fresh.
     */
    fun reset()

    /**
     * Release all native resources. Must be called when the service is destroyed.
     */
    fun release()
}

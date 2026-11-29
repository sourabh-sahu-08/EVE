package com.eve.assistant.wakeword

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pure-JVM unit tests for Phase 4 wake word gating, PCM normalisation,
 * state transitions, and WakeWordEngine lifecycle.
 * Uses a fake WakeWordEngine (does NOT instantiate native sherpa-onnx JNI).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WakeWordEngineTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        WakeWordManager.onServiceEvent(WakeWordEvent.Stopped)
        Dispatchers.resetMain()
    }

    private class FakeWakeWordEngine : WakeWordEngine {
        private var currentTimeMs: Long = 10_000L
        private val gate = WakeWordDetectionGate(
            minConfidenceThreshold = 0.25f,
            debounceMs = 2_000L,
            clockMs = { currentTimeMs }
        )

        var initialized = false
        var released = false
        var resetCount = 0
        var processedChunkCount = 0
        var nextRawConfidence = 0f

        override fun initialize(context: Context) {
            initialized = true
        }

        override fun processAudioChunk(samples: FloatArray): Float {
            if (released) return 0f
            require(samples.isNotEmpty()) { "Audio chunk must not be empty" }
            processedChunkCount++
            return if (gate.evaluate(nextRawConfidence)) nextRawConfidence else 0f
        }

        override fun reset() {
            resetCount++
            gate.reset()
        }

        override fun release() {
            released = true
        }

        fun advanceClock(ms: Long) {
            currentTimeMs += ms
        }
    }

    @Test
    fun confidenceBelowThreshold_returnsNoDetection() {
        val gate = WakeWordDetectionGate(minConfidenceThreshold = 0.25f, debounceMs = 2_000L) { 10_000L }

        assertFalse(gate.evaluate(0.0f))
        assertFalse(gate.evaluate(0.10f))
        assertFalse(gate.evaluate(0.249f))
        assertTrue(gate.evaluate(0.25f))
    }

    @Test
    fun debounce_preventsDoubleTriggerWithinTwoSeconds_thenAllowsTriggerAfterWindow() {
        var clockMs = 1_000L
        val gate = WakeWordDetectionGate(minConfidenceThreshold = 0.25f, debounceMs = 2_000L) { clockMs }

        // First trigger at t=1000ms succeeds
        assertTrue(gate.evaluate(1.0f))

        // At t=1500ms (500ms later) and t=2999ms (1999ms later), trigger must be debounced
        clockMs = 1_500L
        assertFalse(gate.evaluate(1.0f))

        clockMs = 2_999L
        assertFalse(gate.evaluate(0.9f))

        // Exactly at t=3000ms (2000ms elapsed), trigger succeeds again
        clockMs = 3_000L
        assertTrue(gate.evaluate(0.8f))
    }

    @Test
    fun audioBuffer_512SamplePcm16NormalizesToFloatAndRms() {
        val chunkSize = WakeWordAudioCapture.EXPECTED_CHUNK_SAMPLES
        assertEquals(512, chunkSize)
        assertEquals(16_000, WakeWordAudioCapture.EXPECTED_SAMPLE_RATE)

        val pcmInput = ShortArray(chunkSize)
        val floatOutput = FloatArray(chunkSize)

        // Silence -> RMS 0
        val silenceRms = WakeWordAudioCapture.pcm16ToFloatAndRms(pcmInput, chunkSize, floatOutput)
        assertEquals(0f, silenceRms, 0.0001f)

        // Half-scale constant signal -> ~0.5 RMS
        val halfScale: Short = 16384
        pcmInput.fill(halfScale)
        val signalRms = WakeWordAudioCapture.pcm16ToFloatAndRms(pcmInput, chunkSize, floatOutput)
        assertEquals(0.5f, floatOutput[0], 0.001f)
        assertEquals(0.5f, floatOutput[chunkSize - 1], 0.001f)
        assertEquals(0.5f, signalRms, 0.001f)
    }

    @Test
    fun fakeEngine_processesValidAudioAndReleasesCleanly() {
        val engine = FakeWakeWordEngine()
        val chunk = FloatArray(512) { 0.01f }

        // Below threshold -> 0
        engine.nextRawConfidence = 0.20f
        assertEquals(0f, engine.processAudioChunk(chunk), 0.001f)
        assertEquals(1, engine.processedChunkCount)

        // Above threshold -> triggers
        engine.nextRawConfidence = 0.95f
        assertEquals(0.95f, engine.processAudioChunk(chunk), 0.001f)

        // Debounced immediately after -> 0
        assertEquals(0f, engine.processAudioChunk(chunk), 0.001f)

        // Advance past 2000ms debounce window -> triggers again
        engine.advanceClock(2_100L)
        assertEquals(0.95f, engine.processAudioChunk(chunk), 0.001f)

        // Reset & release cleanly
        engine.reset()
        assertEquals(1, engine.resetCount)

        engine.release()
        assertTrue(engine.released)
        assertEquals(0f, engine.processAudioChunk(chunk), 0.001f)
    }

    @Test
    fun wakeWordManager_updatesStateFromServiceEvents() = runTest {
        WakeWordManager.onServiceEvent(WakeWordEvent.Stopped)
        advanceUntilIdle()
        assertEquals(WakeWordState.IDLE, WakeWordManager.state.value)

        WakeWordManager.onServiceEvent(WakeWordEvent.Started)
        advanceUntilIdle()
        assertEquals(WakeWordState.LISTENING, WakeWordManager.state.value)

        // Mic level events must preserve LISTENING state
        WakeWordManager.onServiceEvent(WakeWordEvent.MicLevelChanged(0.4f))
        advanceUntilIdle()
        assertEquals(WakeWordState.LISTENING, WakeWordManager.state.value)

        WakeWordManager.onServiceEvent(WakeWordEvent.Detected)
        advanceUntilIdle()
        assertEquals(WakeWordState.DETECTED, WakeWordManager.state.value)

        WakeWordManager.onServiceEvent(WakeWordEvent.Error("Mic unavailable"))
        advanceUntilIdle()
        assertEquals(WakeWordState.ERROR, WakeWordManager.state.value)

        WakeWordManager.onServiceEvent(WakeWordEvent.Stopped)
        advanceUntilIdle()
        assertEquals(WakeWordState.IDLE, WakeWordManager.state.value)
    }
}

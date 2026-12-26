package com.eve.assistant.wakeword

import android.content.Context
import android.content.ContextWrapper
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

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
        WakeWordManager.resetForTesting()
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

        WakeWordManager.onServiceEvent(WakeWordEvent.Unavailable("Model incompatible"))
        advanceUntilIdle()
        assertEquals(WakeWordState.UNAVAILABLE, WakeWordManager.state.value)
        assertEquals("Model incompatible", WakeWordManager.unavailableReason.value)
    }

    @Test
    fun offlineEngine_validatesAudioChunkDimensionsAndSampleRate() {
        val valid = FloatArray(512) { 0.02f }
        assertNull(OfflineWakeWordEngine.validateAudioChunk(valid, sampleRate = 16_000, channelCount = 1))

        assertNotNull(OfflineWakeWordEngine.validateAudioChunk(valid, sampleRate = 8_000, channelCount = 1))
        assertNotNull(OfflineWakeWordEngine.validateAudioChunk(valid, sampleRate = 16_000, channelCount = 2))
        assertNotNull(OfflineWakeWordEngine.validateAudioChunk(FloatArray(0)))
        assertNotNull(OfflineWakeWordEngine.validateAudioChunk(FloatArray(256)))

        val nanChunk = FloatArray(512) { 0.0f }.apply { this[10] = Float.NaN }
        assertNotNull(OfflineWakeWordEngine.validateAudioChunk(nanChunk))
    }

    @Test
    fun offlineEngine_blocksNativeFactoryWhenPreflightValidationFails() {
        val tmpDir = createTempDirectory("eve-ww-invalid").toFile()
        try {
            val ctx = testContext(tmpDir)
            var factoryCalled = false
            val engine = OfflineWakeWordEngine(
                modelValidator = {
                    WakeWordValidationResult.Invalid("Downsample Reshape mismatch {17,1,128} != {8,2,1,128}")
                },
                spotterFactory = {
                    factoryCalled = true
                    error("Must not invoke native SpotterFactory when validation fails")
                }
            )

            var caught: Throwable? = null
            try {
                engine.initialize(ctx)
            } catch (t: Throwable) {
                caught = t
            }
            assertNotNull(caught)
            assertFalse("Native SpotterFactory must not be invoked on invalid ONNX model", factoryCalled)
            assertTrue(engine.lastValidationResult is WakeWordValidationResult.Invalid)
            assertEquals(0f, engine.processAudioChunk(FloatArray(512)), 0.001f)
            engine.release()
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun offlineEngine_decoderLifecycleAndFailureCleanup() {
        val tmpDir = createTempDirectory("eve-ww-lifecycle").toFile()
        try {
            val ctx = testContext(tmpDir)
            var released = false
            var resetCalls = 0
            var failNextDecode = false
            var decodedKeyword = ""

            val handle = object : SpotterHandle {
                override fun acceptAndDecode(samples: FloatArray, sampleRate: Int): String {
                    assertEquals(16_000, sampleRate)
                    assertEquals(512, samples.size)
                    if (failNextDecode) {
                        throw IllegalStateException("Simulated decode failure")
                    }
                    return decodedKeyword
                }

                override fun reset() {
                    resetCalls++
                }

                override fun release() {
                    released = true
                }
            }

            val engine = OfflineWakeWordEngine(
                modelValidator = {
                    WakeWordValidationResult.Valid(
                        WakeWordModelInfo("zipformer2", 32, 45, 80, 500, 1, 16_000, 512)
                    )
                },
                spotterFactory = { handle }
            )
            engine.initialize(ctx)

            // Silent chunk -> no trigger
            assertEquals(0f, engine.processAudioChunk(FloatArray(512)), 0.001f)
            // Invalid chunk size dropped cleanly without calling decoder
            assertEquals(0f, engine.processAudioChunk(FloatArray(128)), 0.001f)

            // Keyword match -> resets stream & fires confidence
            decodedKeyword = "▁HE Y ▁E VE"
            assertEquals(1.0f, engine.processAudioChunk(FloatArray(512)), 0.001f)
            assertEquals(1, resetCalls)

            // Simulate decoder failure -> releases handle & disables further chunks cleanly
            failNextDecode = true
            var decodeError: Throwable? = null
            try {
                engine.processAudioChunk(FloatArray(512))
            } catch (t: Throwable) {
                decodeError = t
            }
            assertNotNull(decodeError)
            assertTrue("Native SpotterHandle must be released on decode error", released)
            // Subsequent call does not rethrow or invoke broken decoder
            assertEquals(0f, engine.processAudioChunk(FloatArray(512)), 0.001f)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun crashGuard_latchesUnresolvedAbortAndPreventsRestartLoop() {
        val tmpDir = createTempDirectory("eve-ww-guard").toFile()
        try {
            val ctx = testContext(tmpDir)
            WakeWordSettings(ctx).isAlwaysOnEnabled = true

            // First execution writes attempt marker
            assertTrue(WakeWordCrashGuard.beginNativeExecution(ctx))

            // Simulate abrupt SIGABRT termination where clearAttemptMarker never ran:
            // Next process inspection must detect unresolved attempt flag, disable always-on, and mark UNAVAILABLE.
            val reason = WakeWordCrashGuard.checkAndLatchUnresolvedCrash(ctx)
            assertNotNull(reason)
            assertTrue(WakeWordCrashGuard.isUnavailable(ctx))
            assertFalse(WakeWordSettings(ctx).isAlwaysOnEnabled)
            assertFalse(
                "Further automatic native execution must be blocked after unresolved native crash",
                WakeWordCrashGuard.beginNativeExecution(ctx)
            )

            // Explicit user recheck clears latch
            WakeWordCrashGuard.clearUnavailableForUserRecheck(ctx)
            assertFalse(WakeWordCrashGuard.isUnavailable(ctx))
            assertTrue(WakeWordCrashGuard.beginNativeExecution(ctx))
            WakeWordCrashGuard.clearAttemptMarker(ctx)
            assertNull(WakeWordCrashGuard.checkAndLatchUnresolvedCrash(ctx))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    private fun testContext(dir: File): Context {
        val prefs = InMemorySharedPreferences()
        return object : ContextWrapper(null) {
            override fun getFilesDir(): File = dir
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int) = prefs
        }
    }

    private class InMemorySharedPreferences : android.content.SharedPreferences {
        private val data = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?) = (data[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?) =
            @Suppress("UNCHECKED_CAST") (data[key] as? MutableSet<String>) ?: defValues
        override fun getInt(key: String?, defValue: Int) = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long) = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float) = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean) = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?) = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun edit(): android.content.SharedPreferences.Editor = object : android.content.SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = null }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                pending.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
            }
        }
    }
}

package com.eve.assistant.wakeword

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

private const val TAG = "OfflineWakeWordEngine"

// Asset paths relative to app/src/main/assets/
private const val ENCODER = WakeWordModelValidator.ENCODER_ASSET
private const val DECODER = WakeWordModelValidator.DECODER_ASSET
private const val JOINER  = WakeWordModelValidator.JOINER_ASSET
private const val TOKENS  = WakeWordModelValidator.TOKENS_ASSET
private const val KW_FILE = WakeWordModelValidator.KEYWORDS_ASSET

/**
 * Internal abstraction over sherpa-onnx [KeywordSpotter] + [OnlineStream] so JVM tests
 * can verify initialization failure, decoding lifecycle, and native cleanup without loading
 * Android JNI `.so` libraries.
 */
internal interface SpotterHandle {
    fun acceptAndDecode(samples: FloatArray, sampleRate: Int): String
    fun reset()
    fun release()
}

/**
 * On-device wake word engine powered by sherpa-onnx 2.0.3 (Apache 2.0).
 *
 * Uses the GigaSpeech KWS-Zipformer mobile model (int8) with SentencePiece BPE tokenisation.
 * "Hey Eve" is represented as token sequence: ▁HE Y ▁E VE
 *
 * Preflight validation via [WakeWordModelValidator] runs BEFORE native `KeywordSpotter`
 * creation so known malformed ONNX graphs or missing assets fail cleanly in Kotlin rather
 * than aborting the process inside `libsherpa-onnx-jni.so`.
 */
class OfflineWakeWordEngine internal constructor(
    private val sensitivityScore: Float = 1.5f,
    private val threshold: Float = 0.25f,
    private val gate: WakeWordDetectionGate = WakeWordDetectionGate(minConfidenceThreshold = threshold),
    private val expectedChunkSamples: Int = EXPECTED_CHUNK_SAMPLES,
    private val modelValidator: (Context) -> WakeWordValidationResult = { ctx ->
        WakeWordModelValidator.validateFromAssets(
            assetManager = ctx.assets,
            sampleRate = REQUIRED_SAMPLE_RATE,
            channelCount = REQUIRED_CHANNELS,
            pcmBits = REQUIRED_PCM_BITS,
            featureDim = FEATURE_DIM,
            chunkSamples = expectedChunkSamples
        )
    },
    private val spotterFactory: (Context) -> SpotterHandle = { ctx ->
        SherpaSpotterHandle.create(ctx, sensitivityScore, threshold)
    },
) : WakeWordEngine {

    @JvmOverloads
    constructor(
        sensitivityScore: Float = 1.5f,
        threshold: Float = 0.25f,
        gate: WakeWordDetectionGate = WakeWordDetectionGate(minConfidenceThreshold = threshold),
    ) : this(
        sensitivityScore = sensitivityScore,
        threshold = threshold,
        gate = gate,
        expectedChunkSamples = EXPECTED_CHUNK_SAMPLES
    )

    companion object {
        const val REQUIRED_SAMPLE_RATE = WakeWordModelValidator.EXPECTED_SAMPLE_RATE
        const val REQUIRED_CHANNELS = WakeWordModelValidator.EXPECTED_CHANNELS
        const val REQUIRED_PCM_BITS = WakeWordModelValidator.EXPECTED_PCM_BITS
        const val FEATURE_DIM = WakeWordModelValidator.EXPECTED_FEATURE_DIM
        const val EXPECTED_CHUNK_SAMPLES = WakeWordModelValidator.EXPECTED_CHUNK_SAMPLES

        /**
         * Validates audio chunk dimensions, sample rate, channel count, and numeric finiteness
         * before passing PCM samples to sherpa-onnx. Returns an error string, or `null` if valid.
         */
        fun validateAudioChunk(
            samples: FloatArray,
            sampleRate: Int = REQUIRED_SAMPLE_RATE,
            channelCount: Int = REQUIRED_CHANNELS,
            expectedChunkSamples: Int = EXPECTED_CHUNK_SAMPLES
        ): String? {
            if (sampleRate != REQUIRED_SAMPLE_RATE) {
                return "Invalid sample rate: $sampleRate Hz (expected $REQUIRED_SAMPLE_RATE Hz)"
            }
            if (channelCount != REQUIRED_CHANNELS) {
                return "Invalid channel count: $channelCount (expected $REQUIRED_CHANNELS mono)"
            }
            if (samples.isEmpty() || samples.size != expectedChunkSamples) {
                return "Invalid chunk size: ${samples.size} samples (expected $expectedChunkSamples)"
            }
            for (v in samples) {
                if (!v.isFinite()) {
                    return "Audio chunk contains non-finite PCM sample"
                }
            }
            return null
        }
    }

    private val lock = Any()
    private var spotterHandle: SpotterHandle? = null
    @Volatile private var hasFailed = false

    var lastValidationResult: WakeWordValidationResult? = null
        private set

    var lastErrorMessage: String? = null
        private set

    override fun initialize(context: Context) {
        synchronized(lock) {
            releaseInternal()
            hasFailed = false
            lastErrorMessage = null

            val validation = modelValidator(context)
            lastValidationResult = validation
            if (validation is WakeWordValidationResult.Invalid) {
                hasFailed = true
                lastErrorMessage = validation.reason
                throw IllegalStateException(validation.reason)
            }

            logD("Initialising sherpa-onnx KeywordSpotter")
            try {
                spotterHandle = spotterFactory(context)
                logI("KeywordSpotter initialised — listening for 'Hey Eve'")
            } catch (t: Throwable) {
                hasFailed = true
                lastErrorMessage = t.message ?: "Wake-word engine initialization failed"
                releaseInternal()
                throw t
            }
        }
    }

    override fun processAudioChunk(samples: FloatArray): Float {
        if (hasFailed) return 0f

        val chunkErr = validateAudioChunk(
            samples = samples,
            sampleRate = REQUIRED_SAMPLE_RATE,
            channelCount = REQUIRED_CHANNELS,
            expectedChunkSamples = expectedChunkSamples
        )
        if (chunkErr != null) {
            logW("Dropping invalid wake-word audio chunk: $chunkErr")
            return 0f
        }

        synchronized(lock) {
            if (hasFailed) return 0f
            val handle = spotterHandle ?: return 0f
            return try {
                val keyword = handle.acceptAndDecode(samples, REQUIRED_SAMPLE_RATE)
                if (keyword.isNotBlank()) {
                    handle.reset()
                    if (gate.evaluate(1.0f)) {
                        logI("Wake word detected: '$keyword'")
                        1.0f
                    } else {
                        logD("Debounced rapid detection")
                        0f
                    }
                } else {
                    0f
                }
            } catch (t: Throwable) {
                logE("Wake word decoder error — releasing engine cleanly", t)
                hasFailed = true
                lastErrorMessage = t.message ?: "Wake-word decode error"
                releaseInternal()
                throw t
            }
        }
    }

    override fun reset() {
        synchronized(lock) {
            runCatching { spotterHandle?.reset() }
            gate.reset()
            logD("Stream reset")
        }
    }

    override fun release() {
        synchronized(lock) {
            releaseInternal()
            logD("KeywordSpotter released")
        }
    }

    private fun releaseInternal() {
        runCatching { spotterHandle?.release() }
        spotterHandle = null
    }

    private fun logD(msg: String) {
        runCatching { Log.d(TAG, msg) }
    }

    private fun logI(msg: String) {
        runCatching { Log.i(TAG, msg) }
    }

    private fun logW(msg: String) {
        runCatching { Log.w(TAG, msg) }
    }

    private fun logE(msg: String, t: Throwable) {
        runCatching { Log.e(TAG, msg, t) }
    }
}

private class SherpaSpotterHandle(
    private val spotter: KeywordSpotter,
    private val stream: OnlineStream
) : SpotterHandle {

    override fun acceptAndDecode(samples: FloatArray, sampleRate: Int): String {
        stream.acceptWaveform(samples, sampleRate = sampleRate)
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
        }
        return spotter.getResult(stream).keyword
    }

    override fun reset() {
        spotter.reset(stream)
    }

    override fun release() {
        runCatching { stream.release() }
        runCatching { spotter.release() }
    }

    companion object {
        fun create(context: Context, sensitivityScore: Float, threshold: Float): SherpaSpotterHandle {
            val featConfig = FeatureConfig(
                sampleRate = OfflineWakeWordEngine.REQUIRED_SAMPLE_RATE,
                featureDim = OfflineWakeWordEngine.FEATURE_DIM
            )
            val modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = ENCODER,
                    decoder = DECODER,
                    joiner  = JOINER,
                ),
                tokens     = TOKENS,
                numThreads = 2,
                provider   = "cpu",
                modelType  = WakeWordModelValidator.EXPECTED_MODEL_TYPE,
            )
            val kwsConfig = KeywordSpotterConfig(
                featConfig        = featConfig,
                modelConfig       = modelConfig,
                maxActivePaths    = 4,
                keywordsFile      = KW_FILE,
                keywordsScore     = sensitivityScore,
                keywordsThreshold = threshold,
                numTrailingBlanks = 1,
            )
            val spotter = KeywordSpotter(assetManager = context.assets, config = kwsConfig)
            val stream  = spotter.createStream()
            return SherpaSpotterHandle(spotter, stream)
        }
    }
}

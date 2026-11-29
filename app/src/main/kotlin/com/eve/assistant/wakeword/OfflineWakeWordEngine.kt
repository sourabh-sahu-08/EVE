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
private const val SAMPLE_RATE = 16000

// Asset paths relative to app/src/main/assets/
private const val ENCODER = "kws/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
private const val DECODER = "kws/decoder-epoch-12-avg-2-chunk-16-left-64.onnx"
private const val JOINER  = "kws/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
private const val TOKENS  = "kws/tokens.txt"
private const val KW_FILE = "kws/keywords.txt"

/**
 * On-device wake word engine powered by sherpa-onnx 2.0.3 (Apache 2.0).
 *
 * Uses the GigaSpeech KWS-Zipformer mobile model (int8) with SentencePiece BPE tokenisation.
 * "Hey Eve" is represented as token sequence: ▁HE Y ▁E VE
 *
 * IMPORTANT LIMITATION:
 * This model was trained on 10,000 hours of general English speech (GigaSpeech),
 * NOT custom-trained specifically for "Hey Eve". Accuracy and false-positive rate
 * may differ from a dedicated wake-word classifier.
 */
class OfflineWakeWordEngine(
    private val sensitivityScore: Float = 1.5f,
    private val threshold: Float = 0.25f,
    private val gate: WakeWordDetectionGate = WakeWordDetectionGate(minConfidenceThreshold = threshold),
) : WakeWordEngine {

    private var spotter: KeywordSpotter? = null
    private var stream: OnlineStream? = null

    override fun initialize(context: Context) {
        Log.d(TAG, "Initialising sherpa-onnx KeywordSpotter")
        val featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80)
        val modelConfig = OnlineModelConfig(
            transducer = OnlineTransducerModelConfig(
                encoder = ENCODER,
                decoder = DECODER,
                joiner  = JOINER,
            ),
            tokens     = TOKENS,
            numThreads = 2,
            provider   = "cpu",
            modelType  = "zipformer2",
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
        spotter = KeywordSpotter(assetManager = context.assets, config = kwsConfig)
        stream  = spotter!!.createStream()
        Log.i(TAG, "KeywordSpotter initialised — listening for 'Hey Eve'")
    }

    override fun processAudioChunk(samples: FloatArray): Float {
        val s = stream ?: return 0f
        val sp = spotter ?: return 0f

        s.acceptWaveform(samples, sampleRate = SAMPLE_RATE)
        while (sp.isReady(s)) {
            sp.decode(s)
        }
        val result = sp.getResult(s)
        if (result.keyword.isNotBlank()) {
            sp.reset(s)
            if (gate.evaluate(1.0f)) {
                Log.i(TAG, "Wake word detected: '${result.keyword}'")
                return 1.0f
            } else {
                Log.d(TAG, "Debounced rapid detection")
            }
        }
        return 0f
    }

    override fun reset() {
        stream?.let { spotter?.reset(it) }
        Log.d(TAG, "Stream reset")
    }

    override fun release() {
        stream?.release()
        stream = null
        spotter?.release()
        spotter = null
        Log.d(TAG, "KeywordSpotter released")
    }
}

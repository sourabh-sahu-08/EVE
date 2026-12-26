package com.eve.assistant.wakeword

import android.content.res.AssetManager
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Validated static metadata extracted from the KWS model bundle and audio configuration.
 */
data class WakeWordModelInfo(
    val modelType: String?,
    val decodeChunkLen: Int?,
    val encoderT: Int?,
    val featureDim: Int?,
    val tokenCount: Int,
    val keywordCount: Int,
    val sampleRate: Int,
    val chunkSamples: Int
)

/**
 * Outcome of preflight wake-word asset and ONNX graph validation.
 */
sealed interface WakeWordValidationResult {
    data class Valid(val info: WakeWordModelInfo) : WakeWordValidationResult
    data class Invalid(val reason: String, val detail: String? = null) : WakeWordValidationResult
}

/**
 * Abstraction over asset sources so validation works seamlessly on both Android [AssetManager]
 * and JVM filesystem / in-memory unit tests without touching native libraries.
 */
interface WakeWordAssetSource {
    fun open(assetPath: String): InputStream?

    companion object {
        fun fromAssetManager(assetManager: AssetManager): WakeWordAssetSource = object : WakeWordAssetSource {
            override fun open(assetPath: String): InputStream? = runCatching {
                assetManager.open(assetPath)
            }.getOrNull()
        }

        fun fromDirectory(rootDir: File): WakeWordAssetSource = object : WakeWordAssetSource {
            override fun open(assetPath: String): InputStream? {
                val file = File(rootDir, assetPath)
                return if (file.isFile && file.canRead()) file.inputStream() else null
            }
        }

        fun fromBytes(entries: Map<String, ByteArray>): WakeWordAssetSource = object : WakeWordAssetSource {
            override fun open(assetPath: String): InputStream? = entries[assetPath]?.inputStream()
        }
    }
}

/**
 * Pure-Kotlin preflight validator for Sherpa-ONNX keyword spotting assets and audio configuration.
 *
 * Inspects required asset files, token/keyword consistency, audio parameters, and the ONNX
 * encoder protobuf graph before `libsherpa-onnx-jni.so` is ever invoked. This catches known
 * quantized Zipformer2 downsample shape mismatches (e.g., `/downsample/Slice` + `Concat` ->
 * `{17,1,128}` vs `/downsample/Reshape_1` `{8,2,1,128}`) deterministically in Kotlin rather
 * than letting ONNX Runtime abort the process with `SIGABRT`.
 */
object WakeWordModelValidator {

    const val ASSET_DIR = "kws"
    const val ENCODER_ASSET = "$ASSET_DIR/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
    const val DECODER_ASSET = "$ASSET_DIR/decoder-epoch-12-avg-2-chunk-16-left-64.onnx"
    const val JOINER_ASSET = "$ASSET_DIR/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
    const val TOKENS_ASSET = "$ASSET_DIR/tokens.txt"
    const val KEYWORDS_ASSET = "$ASSET_DIR/keywords.txt"

    const val EXPECTED_MODEL_TYPE = "zipformer2"
    const val EXPECTED_SAMPLE_RATE = 16_000
    const val EXPECTED_CHANNELS = 1
    const val EXPECTED_PCM_BITS = 16
    const val EXPECTED_FEATURE_DIM = 80
    const val EXPECTED_CHUNK_SAMPLES = 512

    fun validateFromAssets(
        assetManager: AssetManager,
        sampleRate: Int = EXPECTED_SAMPLE_RATE,
        channelCount: Int = EXPECTED_CHANNELS,
        pcmBits: Int = EXPECTED_PCM_BITS,
        featureDim: Int = EXPECTED_FEATURE_DIM,
        chunkSamples: Int = EXPECTED_CHUNK_SAMPLES,
        expectedModelType: String = EXPECTED_MODEL_TYPE
    ): WakeWordValidationResult = validate(
        source = WakeWordAssetSource.fromAssetManager(assetManager),
        sampleRate = sampleRate,
        channelCount = channelCount,
        pcmBits = pcmBits,
        featureDim = featureDim,
        chunkSamples = chunkSamples,
        expectedModelType = expectedModelType
    )

    fun validateAudioConfig(
        sampleRate: Int,
        channelCount: Int,
        pcmBits: Int,
        featureDim: Int,
        chunkSamples: Int
    ): String? {
        if (sampleRate != EXPECTED_SAMPLE_RATE) {
            return "Unsupported wake-word sample rate: ${sampleRate}Hz (model requires ${EXPECTED_SAMPLE_RATE}Hz)."
        }
        if (channelCount != EXPECTED_CHANNELS) {
            return "Unsupported channel count: $channelCount (model requires mono audio)."
        }
        if (pcmBits != EXPECTED_PCM_BITS) {
            return "Unsupported PCM bit depth: $pcmBits-bit (model requires 16-bit PCM normalized to Float32)."
        }
        if (featureDim != EXPECTED_FEATURE_DIM) {
            return "Unsupported fbank feature dimension: $featureDim (model requires $EXPECTED_FEATURE_DIM)."
        }
        if (chunkSamples <= 0 || chunkSamples > EXPECTED_SAMPLE_RATE) {
            return "Invalid audio chunk size: $chunkSamples samples."
        }
        return null
    }

    fun validate(
        source: WakeWordAssetSource,
        sampleRate: Int = EXPECTED_SAMPLE_RATE,
        channelCount: Int = EXPECTED_CHANNELS,
        pcmBits: Int = EXPECTED_PCM_BITS,
        featureDim: Int = EXPECTED_FEATURE_DIM,
        chunkSamples: Int = EXPECTED_CHUNK_SAMPLES,
        expectedModelType: String = EXPECTED_MODEL_TYPE
    ): WakeWordValidationResult {
        validateAudioConfig(sampleRate, channelCount, pcmBits, featureDim, chunkSamples)?.let { err ->
            return WakeWordValidationResult.Invalid(err)
        }

        val requiredAssets = listOf(ENCODER_ASSET, DECODER_ASSET, JOINER_ASSET, TOKENS_ASSET, KEYWORDS_ASSET)
        val assetBytes = mutableMapOf<String, ByteArray>()
        for (path in requiredAssets) {
            val bytes = source.open(path)?.use { it.readBytes() }
            if (bytes == null || bytes.isEmpty()) {
                return WakeWordValidationResult.Invalid(
                    reason = "Missing or empty wake-word asset: $path"
                )
            }
            assetBytes[path] = bytes
        }

        // Validate tokens.txt
        val tokensText = assetBytes.getValue(TOKENS_ASSET).toString(Charsets.UTF_8)
        val tokenMap = mutableSetOf<String>()
        for (line in tokensText.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val token = trimmed.split(Regex("\\s+"), limit = 2)[0]
            tokenMap.add(token)
        }
        if (tokenMap.isEmpty()) {
            return WakeWordValidationResult.Invalid("Wake-word tokens.txt contains no valid tokens.")
        }

        // Validate keywords.txt against tokens.txt
        val keywordsText = assetBytes.getValue(KEYWORDS_ASSET).toString(Charsets.UTF_8)
        val keywordLines = keywordsText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (keywordLines.isEmpty()) {
            return WakeWordValidationResult.Invalid("Wake-word keywords.txt contains no wake phrases.")
        }
        for (line in keywordLines) {
            val phrasePart = line.substringBefore('@').trim()
            val pieces = phrasePart.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (pieces.isEmpty()) {
                return WakeWordValidationResult.Invalid("Malformed wake-word entry in keywords.txt: '$line'")
            }
            val missingTokens = pieces.filterNot { it in tokenMap }
            if (missingTokens.isNotEmpty()) {
                return WakeWordValidationResult.Invalid(
                    reason = "keywords.txt references tokens absent from tokens.txt: ${missingTokens.joinToString()}"
                )
            }
        }

        // Validate decoder and joiner have non-empty ONNX ModelProto graphs
        val decoderModel = runCatching { parseOnnxModel(assetBytes.getValue(DECODER_ASSET)) }.getOrNull()
        if (decoderModel == null || !decoderModel.hasGraph) {
            return WakeWordValidationResult.Invalid("Corrupt or invalid ONNX decoder asset: $DECODER_ASSET")
        }
        val joinerModel = runCatching { parseOnnxModel(assetBytes.getValue(JOINER_ASSET)) }.getOrNull()
        if (joinerModel == null || !joinerModel.hasGraph) {
            return WakeWordValidationResult.Invalid("Corrupt or invalid ONNX joiner asset: $JOINER_ASSET")
        }

        // Parse and inspect encoder ONNX graph
        val encoderModel = runCatching { parseOnnxModel(assetBytes.getValue(ENCODER_ASSET)) }.getOrNull()
            ?: return WakeWordValidationResult.Invalid("Corrupt or unreadable ONNX encoder asset: $ENCODER_ASSET")

        if (!encoderModel.hasGraph) {
            return WakeWordValidationResult.Invalid("Encoder ONNX file does not contain a valid compute graph.")
        }

        val modelType = encoderModel.metadata["model_type"]
        if (modelType == null || !modelType.equals(expectedModelType, ignoreCase = true)) {
            return WakeWordValidationResult.Invalid(
                reason = "Wake-word encoder model_type mismatch: found '${modelType ?: "missing"}', expected '$expectedModelType'."
            )
        }

        val decodeChunkLen = encoderModel.metadata["decode_chunk_len"]?.toIntOrNull()
        val metadataT = encoderModel.metadata["T"]?.toIntOrNull()

        val xInputDims = encoderModel.inputs["x"]
        if (xInputDims != null) {
            if (xInputDims.size != 3) {
                return WakeWordValidationResult.Invalid(
                    reason = "Encoder input 'x' rank mismatch: expected 3D [1, T, $featureDim], found ${xInputDims}."
                )
            }
            val inputFeatureDim = xInputDims[2]
            if (inputFeatureDim > 0 && inputFeatureDim != featureDim) {
                return WakeWordValidationResult.Invalid(
                    reason = "Encoder input 'x' feature dim mismatch: model expects $inputFeatureDim, configured $featureDim."
                )
            }
            val inputT = xInputDims[1]
            if (metadataT != null && inputT > 0 && inputT != metadataT) {
                return WakeWordValidationResult.Invalid(
                    reason = "Encoder input 'x' time frames ($inputT) disagree with metadata T ($metadataT)."
                )
            }
        }

        // Check Zipformer2 downsample Slice -> Concat -> Reshape consistency
        findDownsampleReshapeMismatch(encoderModel)?.let { mismatch ->
            return WakeWordValidationResult.Invalid(
                reason = "Incompatible wake-word ONNX model ($mismatch). Always-on wake-word is disabled; use manual mic instead.",
                detail = mismatch
            )
        }

        return WakeWordValidationResult.Valid(
            WakeWordModelInfo(
                modelType = modelType,
                decodeChunkLen = decodeChunkLen,
                encoderT = metadataT ?: xInputDims?.getOrNull(1),
                featureDim = xInputDims?.getOrNull(2) ?: featureDim,
                tokenCount = tokenMap.size,
                keywordCount = keywordLines.size,
                sampleRate = sampleRate,
                chunkSamples = chunkSamples
            )
        )
    }

    /**
     * Detects the Zipformer2 downsampler export defect where `/downsample.../Slice` pulls an
     * extra frame before `/downsample.../Concat` + `/downsample.../Reshape`, producing a frame count
     * (e.g. `17`) that violates the hardcoded `Reshape` target tensor `{8, 2, 1, 128}` (`16` frames).
     */
    private fun findDownsampleReshapeMismatch(model: ParsedOnnxModel): String? {
        val producerByOutput = HashMap<String, ParsedNode>(model.nodes.size * 2)
        for (node in model.nodes) {
            for (out in node.outputs) {
                if (out.isNotEmpty()) producerByOutput[out] = node
            }
        }

        val decodeChunkLen = model.metadata["decode_chunk_len"]?.toIntOrNull()
        val expectedStageFrames = decodeChunkLen?.let { if (it >= 2) (it / 2).toLong() else null }

        for (node in model.nodes) {
            if (node.opType != "Reshape" || node.inputs.size < 2) continue
            if (!node.name.contains("downsample", ignoreCase = true)) continue

            val targetShape = model.intInitializers[node.inputs[1]] ?: continue
            if (targetShape.size < 3 || targetShape[0] <= 0 || targetShape[1] <= 0) continue

            val expectedFrames = targetShape[0] * targetShape[1]
            if (expectedStageFrames != null && expectedFrames != expectedStageFrames) continue

            val concatNode = producerByOutput[node.inputs[0]] ?: continue
            if (concatNode.opType != "Concat" || concatNode.inputs.size < 2) continue

            for (concatInput in concatNode.inputs) {
                val sliceNode = producerByOutput[concatInput] ?: continue
                if (sliceNode.opType != "Slice" || sliceNode.inputs.size < 3) continue
                if (!sliceNode.name.contains("downsample", ignoreCase = true)) continue

                val starts = model.intInitializers[sliceNode.inputs[1]] ?: continue
                val ends = model.intInitializers[sliceNode.inputs[2]] ?: continue
                val startIdx = starts.firstOrNull() ?: continue
                val endIdx = ends.firstOrNull() ?: continue

                // An unbounded tail slice with startIdx < expectedFrames yields (expectedFrames - startIdx)
                // extra frames appended to expectedFrames in Concat, making total frames != targetShape product.
                if (startIdx in 0 until expectedFrames && endIdx > expectedFrames) {
                    val actualConcatFrames = expectedFrames + (expectedFrames - startIdx)
                    if (actualConcatFrames % expectedFrames != 0L) {
                        val trailingDims = targetShape.drop(2).joinToString(",")
                        val targetDesc = targetShape.joinToString(",")
                        return "${node.name}: input shape {$actualConcatFrames,$trailingDims} != requested {$targetDesc}"
                    }
                }
            }
        }
        return null
    }

    // =========================================================================
    // Minimal pure-Kotlin ONNX Protobuf Reader
    // =========================================================================

    private data class ParsedNode(
        val name: String,
        val opType: String,
        val inputs: List<String>,
        val outputs: List<String>
    )

    private data class ParsedOnnxModel(
        val hasGraph: Boolean,
        val metadata: Map<String, String>,
        val inputs: Map<String, List<Int>>,
        val intInitializers: Map<String, List<Long>>,
        val nodes: List<ParsedNode>
    )

    private class ProtoReader(
        private val data: ByteArray,
        private var pos: Int = 0,
        private val end: Int = data.size
    ) {
        fun hasRemaining(): Boolean = pos < end

        fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (pos < end && shift < 64) {
                val b = data[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            throw IllegalArgumentException("Truncated varint in ONNX protobuf")
        }

        fun readBytes(): ByteArray {
            val len = readVarint().toInt()
            if (len < 0 || pos + len > end) {
                throw IllegalArgumentException("Invalid length-delimited field ($len)")
            }
            val slice = data.copyOfRange(pos, pos + len)
            pos += len
            return slice
        }

        fun readString(): String = readBytes().toString(Charsets.UTF_8)

        fun skipField(wireType: Int) {
            when (wireType) {
                0 -> readVarint()
                1 -> skipBytes(8)
                2 -> skipBytes(readVarint().toInt())
                5 -> skipBytes(4)
                else -> throw IllegalArgumentException("Unsupported protobuf wire type: $wireType")
            }
        }

        fun skipLengthDelimitedIfLargerThan(maxBytes: Int): ByteArray? {
            val len = readVarint().toInt()
            if (len < 0 || pos + len > end) {
                throw IllegalArgumentException("Invalid length-delimited field ($len)")
            }
            if (len > maxBytes) {
                pos += len
                return null
            }
            val slice = data.copyOfRange(pos, pos + len)
            pos += len
            return slice
        }

        private fun skipBytes(count: Int) {
            if (count < 0 || pos + count > end) {
                throw IllegalArgumentException("Truncated protobuf payload")
            }
            pos += count
        }
    }

    private fun parseOnnxModel(bytes: ByteArray): ParsedOnnxModel {
        val reader = ProtoReader(bytes)
        var hasGraph = false
        val metadata = mutableMapOf<String, String>()
        val inputs = mutableMapOf<String, List<Int>>()
        val intInitializers = mutableMapOf<String, List<Long>>()
        val nodes = mutableListOf<ParsedNode>()

        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            when {
                fieldNum == 7 && wireType == 2 -> {
                    hasGraph = true
                    parseGraph(reader.readBytes(), inputs, intInitializers, nodes)
                }
                fieldNum == 14 && wireType == 2 -> {
                    val (k, v) = parseStringEntry(reader.readBytes())
                    if (k != null && v != null) metadata[k] = v
                }
                else -> reader.skipField(wireType)
            }
        }
        return ParsedOnnxModel(hasGraph, metadata, inputs, intInitializers, nodes)
    }

    private fun parseStringEntry(bytes: ByteArray): Pair<String?, String?> {
        val reader = ProtoReader(bytes)
        var key: String? = null
        var value: String? = null
        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            when {
                fieldNum == 1 && wireType == 2 -> key = reader.readString()
                fieldNum == 2 && wireType == 2 -> value = reader.readString()
                else -> reader.skipField(wireType)
            }
        }
        return key to value
    }

    private fun parseGraph(
        bytes: ByteArray,
        inputs: MutableMap<String, List<Int>>,
        intInitializers: MutableMap<String, List<Long>>,
        nodes: MutableList<ParsedNode>
    ) {
        val reader = ProtoReader(bytes)
        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            when {
                fieldNum == 1 && wireType == 2 -> nodes.add(parseNode(reader.readBytes()))
                fieldNum == 5 && wireType == 2 -> parseTensorIntValues(reader.readBytes())?.let { (name, values) ->
                    intInitializers[name] = values
                }
                fieldNum == 11 && wireType == 2 -> parseValueInfo(reader.readBytes())?.let { (name, dims) ->
                    inputs[name] = dims
                }
                else -> reader.skipField(wireType)
            }
        }
    }

    private fun parseNode(bytes: ByteArray): ParsedNode {
        val reader = ProtoReader(bytes)
        val inputs = mutableListOf<String>()
        val outputs = mutableListOf<String>()
        var name = ""
        var opType = ""
        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            when {
                fieldNum == 1 && wireType == 2 -> inputs.add(reader.readString())
                fieldNum == 2 && wireType == 2 -> outputs.add(reader.readString())
                fieldNum == 3 && wireType == 2 -> name = reader.readString()
                fieldNum == 4 && wireType == 2 -> opType = reader.readString()
                else -> reader.skipField(wireType)
            }
        }
        return ParsedNode(name, opType, inputs, outputs)
    }

    private fun parseTensorIntValues(bytes: ByteArray): Pair<String, List<Long>>? {
        val reader = ProtoReader(bytes)
        var name = ""
        var dataType = 0
        val int32Vals = mutableListOf<Long>()
        val int64Vals = mutableListOf<Long>()
        var rawData: ByteArray? = null

        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            when {
                fieldNum == 2 && wireType == 0 -> dataType = reader.readVarint().toInt()
                fieldNum == 4 && wireType == 0 -> int32Vals.add(reader.readVarint().toInt().toLong())
                fieldNum == 4 && wireType == 2 -> readPackedVarints(reader.readBytes()).forEach {
                    int32Vals.add(it.toInt().toLong())
                }
                fieldNum == 7 && wireType == 0 -> int64Vals.add(reader.readVarint())
                fieldNum == 7 && wireType == 2 -> int64Vals.addAll(readPackedVarints(reader.readBytes()))
                fieldNum == 8 && wireType == 2 -> name = reader.readString()
                fieldNum == 9 && wireType == 2 -> rawData = reader.skipLengthDelimitedIfLargerThan(1024)
                else -> reader.skipField(wireType)
            }
        }

        if (name.isEmpty()) return null
        // Only decode integer shape/index tensors (dataType 6 = INT32, 7 = INT64)
        if (int64Vals.isNotEmpty()) return name to int64Vals
        if (int32Vals.isNotEmpty()) return name to int32Vals

        val raw = rawData ?: return null
        if (raw.isEmpty()) return null
        return when {
            dataType == 7 && raw.size % 8 == 0 -> {
                val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
                val vals = List(raw.size / 8) { bb.getLong() }
                name to vals
            }
            dataType == 6 && raw.size % 4 == 0 -> {
                val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
                val vals = List(raw.size / 4) { bb.getInt().toLong() }
                name to vals
            }
            else -> null
        }
    }

    private fun readPackedVarints(bytes: ByteArray): List<Long> {
        val r = ProtoReader(bytes)
        val out = mutableListOf<Long>()
        while (r.hasRemaining()) out.add(r.readVarint())
        return out
    }

    private fun parseValueInfo(bytes: ByteArray): Pair<String, List<Int>>? {
        val reader = ProtoReader(bytes)
        var name = ""
        var dims: List<Int>? = null
        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            when {
                fieldNum == 1 && wireType == 2 -> name = reader.readString()
                fieldNum == 2 && wireType == 2 -> dims = parseTypeProtoDims(reader.readBytes())
                else -> reader.skipField(wireType)
            }
        }
        return if (name.isNotEmpty() && dims != null) name to dims else null
    }

    private fun parseTypeProtoDims(bytes: ByteArray): List<Int>? {
        val reader = ProtoReader(bytes)
        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            if (fieldNum == 1 && wireType == 2) {
                return parseTensorTypeDims(reader.readBytes())
            } else {
                reader.skipField(wireType)
            }
        }
        return null
    }

    private fun parseTensorTypeDims(bytes: ByteArray): List<Int>? {
        val reader = ProtoReader(bytes)
        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            if (fieldNum == 2 && wireType == 2) {
                return parseShapeProto(reader.readBytes())
            } else {
                reader.skipField(wireType)
            }
        }
        return null
    }

    private fun parseShapeProto(bytes: ByteArray): List<Int> {
        val reader = ProtoReader(bytes)
        val dims = mutableListOf<Int>()
        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            if (fieldNum == 1 && wireType == 2) {
                dims.add(parseDimensionValue(reader.readBytes()))
            } else {
                reader.skipField(wireType)
            }
        }
        return dims
    }

    private fun parseDimensionValue(bytes: ByteArray): Int {
        val reader = ProtoReader(bytes)
        var dimVal = -1
        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            if (fieldNum == 1 && wireType == 0) {
                dimVal = reader.readVarint().toInt()
            } else {
                reader.skipField(wireType)
            }
        }
        return dimVal
    }
}

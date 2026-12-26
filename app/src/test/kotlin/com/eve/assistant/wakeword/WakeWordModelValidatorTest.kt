package com.eve.assistant.wakeword

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * JVM unit tests verifying preflight KWS ONNX/asset/audio validation using both
 * the actual bundled `app/src/main/assets/kws/` files and synthetic ONNX graphs.
 */
class WakeWordModelValidatorTest {

    private fun resolveAssetsDir(): File {
        val candidates = listOf(
            File("src/main/assets"),
            File("app/src/main/assets"),
            File("D:/EVE/app/src/main/assets")
        )
        return candidates.first { it.isDirectory }
    }

    @Test
    fun bundledKwsAssets_detectDownsampleReshapeDefectBeforeJniCrash() {
        val assetsDir = resolveAssetsDir()
        val result = WakeWordModelValidator.validate(
            source = WakeWordAssetSource.fromDirectory(assetsDir),
            sampleRate = 16_000,
            channelCount = 1,
            pcmBits = 16,
            featureDim = 80,
            chunkSamples = 512
        )

        assertTrue("Expected Invalid due to Zipformer2 downsample Reshape mismatch, got $result", result is WakeWordValidationResult.Invalid)
        val invalid = result as WakeWordValidationResult.Invalid
        val detail = invalid.detail
        assertNotNull(detail)
        assertTrue(
            "Expected detail mentioning downsample/Reshape and {17,...} vs {8,2,1,128}, got: $detail",
            detail != null &&
                detail.contains("Reshape") &&
                detail.contains("17") &&
                detail.contains("8,2,1,128")
        )
    }

    @Test
    fun syntheticValidZipformer2Bundle_passesValidation() {
        val entries = buildValidSyntheticBundle()
        val result = WakeWordModelValidator.validate(
            source = WakeWordAssetSource.fromBytes(entries),
            sampleRate = 16_000,
            channelCount = 1,
            pcmBits = 16,
            featureDim = 80,
            chunkSamples = 512
        )

        assertTrue("Expected Valid result, got $result", result is WakeWordValidationResult.Valid)
        val info = (result as WakeWordValidationResult.Valid).info
        assertEquals("zipformer2", info.modelType)
        assertEquals(32, info.decodeChunkLen)
        assertEquals(45, info.encoderT)
        assertEquals(80, info.featureDim)
        assertEquals(16_000, info.sampleRate)
        assertEquals(512, info.chunkSamples)
    }

    @Test
    fun incompleteOrMissingModelAssets_failCleanly() {
        val base = buildValidSyntheticBundle().toMutableMap()
        base.remove(WakeWordModelValidator.JOINER_ASSET)

        val result = WakeWordModelValidator.validate(WakeWordAssetSource.fromBytes(base))
        assertTrue(result is WakeWordValidationResult.Invalid)
        assertTrue((result as WakeWordValidationResult.Invalid).reason.contains("Missing or empty"))
    }

    @Test
    fun emptyOrCorruptOnnxAsset_failsCleanly() {
        val corrupted = buildValidSyntheticBundle().toMutableMap()
        corrupted[WakeWordModelValidator.DECODER_ASSET] = byteArrayOf(0x01, 0x02, 0x03)

        val result = WakeWordModelValidator.validate(WakeWordAssetSource.fromBytes(corrupted))
        assertTrue(result is WakeWordValidationResult.Invalid)
        assertTrue((result as WakeWordValidationResult.Invalid).reason.contains("Corrupt or invalid"))
    }

    @Test
    fun keywordsReferencingMissingTokens_failCleanly() {
        val broken = buildValidSyntheticBundle().toMutableMap()
        broken[WakeWordModelValidator.KEYWORDS_ASSET] = "▁UNKNOWN_TOKEN @HEY_EVE\n".toByteArray()

        val result = WakeWordModelValidator.validate(WakeWordAssetSource.fromBytes(broken))
        assertTrue(result is WakeWordValidationResult.Invalid)
        assertTrue((result as WakeWordValidationResult.Invalid).reason.contains("absent from tokens.txt"))
    }

    @Test
    fun invalidSampleRateChannelOrChunkSize_failsAudioConfigValidation() {
        val validSource = WakeWordAssetSource.fromBytes(buildValidSyntheticBundle())

        val badRate = WakeWordModelValidator.validate(validSource, sampleRate = 44_100)
        assertTrue(badRate is WakeWordValidationResult.Invalid)
        assertTrue((badRate as WakeWordValidationResult.Invalid).reason.contains("16000Hz"))

        val badChannels = WakeWordModelValidator.validate(validSource, channelCount = 2)
        assertTrue(badChannels is WakeWordValidationResult.Invalid)
        assertTrue((badChannels as WakeWordValidationResult.Invalid).reason.contains("mono"))

        val badChunk = WakeWordModelValidator.validate(validSource, chunkSamples = 0)
        assertTrue(badChunk is WakeWordValidationResult.Invalid)

        val badFeatDim = WakeWordModelValidator.validate(validSource, featureDim = 40)
        assertTrue(badFeatDim is WakeWordValidationResult.Invalid)
    }

    // -------------------------------------------------------------------------
    // Minimal protobuf builders for synthetic ONNX test models
    // -------------------------------------------------------------------------

    private fun buildValidSyntheticBundle(): Map<String, ByteArray> {
        val tokens = "<blk> 0\n▁HE 1\nY 2\n▁E 3\nVE 4\n".toByteArray()
        val keywords = "▁HE Y ▁E VE\n".toByteArray()
        val minimalDecoder = encodeModelProto(metadata = mapOf("vocab_size" to "500"), includeGraph = true)
        val validEncoder = encodeZipformerEncoder(sliceStart = 16L, reshapeDims = longArrayOf(8, 2, 1, 128))
        return mapOf(
            WakeWordModelValidator.ENCODER_ASSET to validEncoder,
            WakeWordModelValidator.DECODER_ASSET to minimalDecoder,
            WakeWordModelValidator.JOINER_ASSET to minimalDecoder,
            WakeWordModelValidator.TOKENS_ASSET to tokens,
            WakeWordModelValidator.KEYWORDS_ASSET to keywords
        )
    }

    private fun encodeZipformerEncoder(sliceStart: Long, reshapeDims: LongArray): ByteArray {
        val sliceStartsInit = encodeInt64Tensor("starts_t", longArrayOf(sliceStart))
        val sliceEndsInit = encodeInt64Tensor("ends_t", longArrayOf(Long.MAX_VALUE))
        val reshapeTargetInit = encodeInt64Tensor("shape_t", reshapeDims)

        val sliceNode = encodeNode("/downsample/Slice", "Slice", listOf("base_frames", "starts_t", "ends_t"), listOf("slice_out"))
        val concatNode = encodeNode("/downsample/Concat_1", "Concat", listOf("base_frames", "slice_out"), listOf("concat_out"))
        val reshapeNode = encodeNode("/downsample/Reshape_1", "Reshape", listOf("concat_out", "shape_t"), listOf("reshape_out"))

        val xInput = encodeValueInfo("x", intArrayOf(1, 45, 80))

        val graph = ByteArrayOutputStream().apply {
            write(pbFieldBytes(1, sliceNode))
            write(pbFieldBytes(1, concatNode))
            write(pbFieldBytes(1, reshapeNode))
            write(pbFieldBytes(5, sliceStartsInit))
            write(pbFieldBytes(5, sliceEndsInit))
            write(pbFieldBytes(5, reshapeTargetInit))
            write(pbFieldBytes(11, xInput))
        }.toByteArray()

        return encodeModelProto(
            metadata = mapOf(
                "model_type" to "zipformer2",
                "decode_chunk_len" to "32",
                "T" to "45"
            ),
            includeGraph = true,
            customGraphBytes = graph
        )
    }

    private fun encodeModelProto(
        metadata: Map<String, String>,
        includeGraph: Boolean,
        customGraphBytes: ByteArray = byteArrayOf(0x0A, 0x00)
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(pbVarintField(1, 8)) // ir_version = 8
        if (includeGraph) {
            out.write(pbFieldBytes(7, customGraphBytes))
        }
        metadata.forEach { (k, v) ->
            val entry = pbFieldString(1, k) + pbFieldString(2, v)
            out.write(pbFieldBytes(14, entry))
        }
        return out.toByteArray()
    }

    private fun encodeNode(name: String, opType: String, inputs: List<String>, outputs: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        inputs.forEach { out.write(pbFieldString(1, it)) }
        outputs.forEach { out.write(pbFieldString(2, it)) }
        out.write(pbFieldString(3, name))
        out.write(pbFieldString(4, opType))
        return out.toByteArray()
    }

    private fun encodeInt64Tensor(name: String, values: LongArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(pbVarintField(2, 7)) // INT64
        values.forEach { out.write(pbVarintField(7, it)) }
        out.write(pbFieldString(8, name))
        return out.toByteArray()
    }

    private fun encodeValueInfo(name: String, dims: IntArray): ByteArray {
        val shape = ByteArrayOutputStream()
        dims.forEach { dim ->
            shape.write(pbFieldBytes(1, pbVarintField(1, dim.toLong())))
        }
        val tensorType = pbFieldBytes(2, shape.toByteArray())
        val typeProto = pbFieldBytes(1, tensorType)
        return pbFieldString(1, name) + pbFieldBytes(2, typeProto)
    }

    private fun pbFieldString(fieldNum: Int, text: String): ByteArray =
        pbFieldBytes(fieldNum, text.toByteArray(Charsets.UTF_8))

    private fun pbFieldBytes(fieldNum: Int, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        writeVarint(out, ((fieldNum shl 3) or 2).toLong())
        writeVarint(out, data.size.toLong())
        out.write(data)
        return out.toByteArray()
    }

    private fun pbVarintField(fieldNum: Int, value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        writeVarint(out, (fieldNum shl 3).toLong())
        writeVarint(out, value)
        return out.toByteArray()
    }

    private fun writeVarint(out: ByteArrayOutputStream, raw: Long) {
        var v = raw
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                return
            }
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
    }
}

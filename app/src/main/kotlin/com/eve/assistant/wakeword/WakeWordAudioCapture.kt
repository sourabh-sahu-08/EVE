package com.eve.assistant.wakeword

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import kotlin.math.sqrt

private const val TAG = "WakeWordAudioCapture"
private const val SAMPLE_RATE = 16000
private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
// 512 samples ≈ 32 ms at 16 kHz — ideal chunk size for streaming Zipformer KWS
private const val CHUNK_SAMPLES = 512

/**
 * Captures PCM-16 audio from the microphone on a dedicated background thread,
 * converts each chunk to normalised Float32 in [-1, 1], and delivers it via [onAudioChunk].
 *
 * Owns the [AudioRecord] exclusively — callers must invoke [stop] from outside the capture
 * thread (or post via Handler) so the [AudioRecord] is fully released before [SpeechRecognitionManager]
 * opens its recognition session.
 */
class WakeWordAudioCapture(
    private val enableNoiseSuppressor: Boolean = true,
    private val onAudioChunk: (samples: FloatArray, rms: Float) -> Unit,
) {

    @Volatile private var isRunning = false
    private var audioRecord: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var captureThread: Thread? = null

    private val minBufferSize = AudioRecord.getMinBufferSize(
        SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT
    ).coerceAtLeast(CHUNK_SAMPLES * 2 * 4)

    /**
     * Start audio capture. Caller is responsible for verifying RECORD_AUDIO permission first.
     */
    @SuppressLint("MissingPermission")
    @Throws(SecurityException::class, IllegalStateException::class)
    fun start() {
        if (isRunning) return

        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            CHANNEL_CONFIG,
            AUDIO_FORMAT,
            minBufferSize,
        )

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("AudioRecord failed to initialise — check RECORD_AUDIO permission")
        }

        audioRecord = record
        if (enableNoiseSuppressor) {
            runCatching {
                if (NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = NoiseSuppressor.create(record.audioSessionId)?.apply {
                        enabled = true
                    }
                }
            }
        }
        isRunning = true
        record.startRecording()

        captureThread = Thread({
            val shortBuf = ShortArray(CHUNK_SAMPLES)
            val floatBuf = FloatArray(CHUNK_SAMPLES)
            Log.d(TAG, "Audio capture thread started")
            try {
                while (isRunning) {
                    val read = record.read(shortBuf, 0, CHUNK_SAMPLES)
                    if (read <= 0 || !isRunning) continue

                    val rms = pcm16ToFloatAndRms(shortBuf, read, floatBuf)
                    onAudioChunk(floatBuf.copyOf(read), rms)
                }
            } finally {
                Log.d(TAG, "Audio capture thread exited")
            }
        }, "eve-wakeword-capture").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * Non-blocking signal to exit the capture loop immediately (safe to call from captureThread).
     */
    fun requestStop() {
        isRunning = false
    }

    /**
     * Stop capture and release [AudioRecord] synchronously.
     * Safe if accidentally invoked on captureThread (skips self-join).
     */
    fun stop() {
        isRunning = false
        val thread = captureThread
        captureThread = null
        if (thread != null && Thread.currentThread() !== thread) {
            try {
                thread.join(1_500)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
        audioRecord?.apply {
            try { stop() } catch (_: Exception) {}
            try { release() } catch (_: Exception) {}
        }
        audioRecord = null
        Log.d(TAG, "AudioRecord released")
    }

    companion object {
        internal const val EXPECTED_SAMPLE_RATE = SAMPLE_RATE
        internal const val EXPECTED_CHUNK_SAMPLES = CHUNK_SAMPLES

        /**
         * Normalises PCM-16 samples into Float32 [-1, 1] and returns the RMS energy in [0, 1].
         */
        internal fun pcm16ToFloatAndRms(
            input: ShortArray,
            length: Int,
            output: FloatArray,
        ): Float {
            if (length <= 0) return 0f
            var sumSq = 0.0
            for (i in 0 until length) {
                val f = input[i] / 32768f
                output[i] = f
                sumSq += (f * f).toDouble()
            }
            return sqrt(sumSq / length).toFloat().coerceIn(0f, 1f)
        }
    }
}

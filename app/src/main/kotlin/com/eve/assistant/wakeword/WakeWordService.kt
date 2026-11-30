package com.eve.assistant.wakeword

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

private const val TAG = "WakeWordService"
private const val WAKE_LOCK_TAG = "EVE:WakeWordWakeLock"

/**
 * Foreground service that owns the microphone and runs the sherpa-onnx
 * keyword spotter continuously while the user has "Always-On Listening" enabled.
 *
 * Key design constraints:
 * - Declared with foregroundServiceType="microphone" (Android 10+ / Android 15).
 * - Must be started from explicit foreground user interaction (Android 15 restriction).
 * - Stops and releases AudioRecord completely BEFORE emitting WakeWordEvent.Detected.
 * - Reuses the native KeywordSpotter engine across pause/resume cycles (no leak).
 * - Acquires a CPU-only PARTIAL_WAKE_LOCK so inference runs with screen locked.
 * - Does NOT auto-start from BOOT_COMPLETED (Android 15 prohibits it).
 */
class WakeWordService : Service() {

    companion object {
        const val ACTION_STOP   = "com.eve.assistant.wakeword.ACTION_STOP"
        const val ACTION_PAUSE  = "com.eve.assistant.wakeword.ACTION_PAUSE"
        const val ACTION_RESUME = "com.eve.assistant.wakeword.ACTION_RESUME"

        private val _events = MutableSharedFlow<WakeWordEvent>(extraBufferCapacity = 16)
        val events = _events.asSharedFlow()

        internal fun emitEvent(event: WakeWordEvent) {
            _events.tryEmit(event)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var audioCapture: WakeWordAudioCapture? = null
    private var engine: WakeWordEngine? = null
    private var notifManager: WakeWordNotificationManager? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile private var isForegroundStarted = false
    @Volatile private var isPaused = false

    override fun onCreate() {
        super.onCreate()
        notifManager = WakeWordNotificationManager(this)
        Log.d(TAG, "Service created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                WakeWordSettings(this).isAlwaysOnEnabled = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                if (!isForegroundStarted) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                pauseCapture()
                return START_STICKY
            }
            ACTION_RESUME -> {
                if (!isForegroundStarted) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                resumeCapture()
                return START_STICKY
            }
        }

        // Normal start — promote to foreground and begin listening
        if (!startForegroundCompat()) {
            stopSelf()
            return START_NOT_STICKY
        }
        isForegroundStarted = true
        acquireWakeLock()
        startListening()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        stopCaptureAndEngine()
        isForegroundStarted = false
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {}
        wakeLock = null
        Log.d(TAG, "Service destroyed")
        super.onDestroy()
    }

    private fun startForegroundCompat(): Boolean {
        return try {
            val notification = notifManager!!.buildListeningNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "Missing permission for microphone foreground service", e)
            _events.tryEmit(WakeWordEvent.Error("Microphone permission denied for background listening"))
            false
        } catch (e: Exception) {
            Log.e(TAG, "Unable to enter foreground: ${e.message}", e)
            _events.tryEmit(WakeWordEvent.Error("Unable to start foreground service: ${e.message}"))
            false
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
            // This service is explicitly user-enabled and owns a continuous listener.
            // A one-hour timeout silently stopped protecting locked-screen inference
            // while leaving the foreground service and notification active.
            acquire()
        }
    }

    private fun ensureEngineInitialized(): WakeWordEngine? {
        engine?.let { return it }
        val settings = WakeWordSettings(this)
        val eng = OfflineWakeWordEngine(sensitivityScore = settings.sensitivityScore)
        return try {
            eng.initialize(this)
            engine = eng
            eng
        } catch (e: Exception) {
            Log.e(TAG, "Engine init failed: ${e.message}", e)
            _events.tryEmit(WakeWordEvent.Error("Wake word engine failed to load: ${e.message}"))
            stopSelf()
            null
        }
    }

    private fun startListening() {
        if (audioCapture != null) return
        isPaused = false

        val eng = ensureEngineInitialized() ?: return
        val capture = WakeWordAudioCapture { samples, rms ->
            if (isPaused) return@WakeWordAudioCapture
            _events.tryEmit(WakeWordEvent.MicLevelChanged(rms))
            val confidence = eng.processAudioChunk(samples)
            if (confidence >= 1.0f) {
                isPaused = true
                // Immediately signal capture thread to stop looping
                audioCapture?.requestStop()
                // Release AudioRecord cleanly on mainHandler BEFORE emitting Detected event
                mainHandler.post {
                    pauseCapture()
                    Log.i(TAG, "Hey Eve detected & AudioRecord released -> handing off to SpeechRecognizer")
                    _events.tryEmit(WakeWordEvent.Detected)
                }
            }
        }

        try {
            capture.start()
            audioCapture = capture
            _events.tryEmit(WakeWordEvent.Started)
            Log.i(TAG, "Listening for 'Hey Eve'")
        } catch (se: SecurityException) {
            Log.e(TAG, "RECORD_AUDIO permission denied", se)
            _events.tryEmit(WakeWordEvent.Error("Microphone permission denied"))
            stopSelf()
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord start failed: ${e.message}", e)
            _events.tryEmit(WakeWordEvent.Error("Microphone unavailable: ${e.message}"))
            stopSelf()
        }
    }

    private fun pauseCapture() {
        isPaused = true
        audioCapture?.stop()
        audioCapture = null
        Log.d(TAG, "Capture paused — mic released")
    }

    private fun resumeCapture() {
        if (!WakeWordSettings(this).isAlwaysOnEnabled) {
            Log.d(TAG, "Always-on disabled — ignoring resume and stopping")
            stopSelf()
            return
        }
        Log.d(TAG, "Resuming wake word capture")
        acquireWakeLock()
        engine?.reset()
        startListening()
    }

    private fun stopCaptureAndEngine() {
        isPaused = true
        audioCapture?.stop()
        audioCapture = null
        engine?.release()
        engine = null
        _events.tryEmit(WakeWordEvent.Stopped)
    }
}

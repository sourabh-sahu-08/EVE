package com.eve.assistant.wakeword

import android.app.Application
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.flow.SharedFlow

private const val TAG = "WakeWordService"
private const val WAKE_LOCK_TAG = "EVE:WakeWordWakeLock"

/**
 * Foreground service that owns the microphone and runs the sherpa-onnx
 * keyword spotter continuously while the user has "Always-On Listening" enabled.
 *
 * Key design constraints:
 * - Isolated in `android:process=":wakeword"` so native ONNX/C++ aborts (`SIGABRT`)
 *   cannot crash the main EVE UI or manual speech recognition pipeline.
 * - Preflight validates ONNX assets + runs [WakeWordCrashGuard] before JNI init.
 * - Never enters a restart loop on model/native failure (uses `START_NOT_STICKY` + persists unavailable).
 * - Declared with `foregroundServiceType="microphone"` (Android 10+ / Android 15).
 * - Must be started from explicit foreground user interaction (Android 15 restriction).
 * - Stops and releases AudioRecord completely BEFORE emitting WakeWordEvent.Detected.
 */
class WakeWordService : Service() {

    companion object {
        const val ACTION_STOP   = "com.eve.assistant.wakeword.ACTION_STOP"
        const val ACTION_PAUSE  = "com.eve.assistant.wakeword.ACTION_PAUSE"
        const val ACTION_RESUME = "com.eve.assistant.wakeword.ACTION_RESUME"

        const val ACTION_WAKEWORD_IPC_EVENT = "com.eve.assistant.wakeword.IPC_EVENT"
        const val EXTRA_EVENT_TYPE          = "event_type"
        const val EXTRA_MESSAGE             = "message"
        const val EXTRA_RMS                 = "rms"
        const val EXTRA_SENSITIVITY_SCORE   = "sensitivity_score"
        const val EXTRA_NOISE_SUPPRESSION   = "noise_suppression"

        const val EVENT_STARTED     = "STARTED"
        const val EVENT_STOPPED     = "STOPPED"
        const val EVENT_DETECTED    = "DETECTED"
        const val EVENT_MIC_LEVEL   = "MIC_LEVEL"
        const val EVENT_ERROR       = "ERROR"
        const val EVENT_UNAVAILABLE = "UNAVAILABLE"

        val events: SharedFlow<WakeWordEvent> get() = WakeWordManager.events

        internal fun emitEvent(event: WakeWordEvent) {
            WakeWordManager.emitEvent(event)
        }

        private fun isIsolatedWakeWordProcess(): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val proc = runCatching { Application.getProcessName() }.getOrNull().orEmpty()
                return proc.endsWith(":wakeword")
            }
            val cmdline = runCatching {
                java.io.File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n')
            }.getOrNull().orEmpty()
            return cmdline.endsWith(":wakeword")
        }
    }

    private val binder = Binder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var audioCapture: WakeWordAudioCapture? = null
    private var engine: WakeWordEngine? = null
    private var notifManager: WakeWordNotificationManager? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile private var isForegroundStarted = false
    @Volatile private var isPaused = false
    @Volatile private var firstChunkSucceeded = false
    @Volatile private var lastMicBroadcastMs = 0L
    @Volatile private var configuredSensitivityScore: Float? = null
    @Volatile private var configuredNoiseSuppression: Boolean? = null

    override fun onCreate() {
        super.onCreate()
        notifManager = WakeWordNotificationManager(this)
        Log.d(TAG, "Service created (isolatedProcess=${isIsolatedWakeWordProcess()})")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null) {
            if (intent.hasExtra(EXTRA_SENSITIVITY_SCORE)) {
                configuredSensitivityScore = intent.getFloatExtra(EXTRA_SENSITIVITY_SCORE, 1.5f)
            }
            if (intent.hasExtra(EXTRA_NOISE_SUPPRESSION)) {
                configuredNoiseSuppression = intent.getBooleanExtra(EXTRA_NOISE_SUPPRESSION, true)
            }
        }

        when (intent?.action) {
            ACTION_STOP -> {
                WakeWordSettings(this).isAlwaysOnEnabled = false
                WakeWordCrashGuard.clearAttemptMarker(this)
                stopForegroundCompat()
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
                if (WakeWordCrashGuard.isUnavailable(this)) {
                    failAndStopUnavailable(
                        WakeWordCrashGuard.getUnavailableReason(this)
                            ?: "Wake-word engine unavailable"
                    )
                    return START_NOT_STICKY
                }
                resumeCapture()
                return START_STICKY
            }
        }

        // Check persistent crash / validation unavailability BEFORE entering active listening
        WakeWordCrashGuard.checkAndLatchUnresolvedCrash(this)?.let { crashReason ->
            failAndStopUnavailable(crashReason)
            return START_NOT_STICKY
        }

        // Normal start — promote to foreground and begin listening
        if (!startForegroundCompat()) {
            stopSelf()
            return START_NOT_STICKY
        }
        isForegroundStarted = true
        acquireWakeLock()
        return if (startListening()) START_STICKY else START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        WakeWordCrashGuard.clearAttemptMarker(this)
        stopCaptureAndEngine()
        isForegroundStarted = false
        releaseWakeLock()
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
            dispatchEvent(WakeWordEvent.Error("Microphone permission denied for background listening"))
            false
        } catch (e: Exception) {
            Log.e(TAG, "Unable to enter foreground: ${e.message}", e)
            dispatchEvent(WakeWordEvent.Error("Unable to start foreground service: ${e.message}"))
            false
        }
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
        isForegroundStarted = false
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {}
        wakeLock = null
    }

    private fun ensureEngineInitialized(): WakeWordEngine? {
        engine?.let { return it }

        if (!WakeWordCrashGuard.beginNativeExecution(this)) {
            val reason = WakeWordCrashGuard.getUnavailableReason(this)
                ?: "Wake-word engine disabled due to prior native abort."
            failAndStopUnavailable(reason)
            return null
        }

        val sensitivity = configuredSensitivityScore ?: WakeWordSettings(this).sensitivityScore
        val eng = OfflineWakeWordEngine(sensitivityScore = sensitivity)
        return try {
            eng.initialize(this)
            engine = eng
            eng
        } catch (t: Throwable) {
            Log.e(TAG, "Engine init failed safely without process abort: ${t.message}", t)
            runCatching { eng.release() }
            WakeWordCrashGuard.clearAttemptMarker(this)
            val reason = t.message?.takeIf { it.isNotBlank() }
                ?: "Wake-word engine failed to initialize"
            failAndStopUnavailable(reason)
            null
        }
    }

    private fun startListening(): Boolean {
        if (audioCapture != null) return true
        isPaused = false
        firstChunkSucceeded = false

        val eng = ensureEngineInitialized() ?: return false
        val useNs = configuredNoiseSuppression ?: runCatching {
            com.eve.assistant.data.local.AssistantPreferencesManager.get(this)
                .preferences.value.isNoiseSuppressionEnabled
        }.getOrDefault(true)

        val capture = WakeWordAudioCapture(
            enableNoiseSuppressor = useNs
        ) { samples, rms ->
            if (isPaused) return@WakeWordAudioCapture

            val now = System.currentTimeMillis()
            if (now - lastMicBroadcastMs >= 100L) {
                lastMicBroadcastMs = now
                dispatchEvent(WakeWordEvent.MicLevelChanged(rms))
            }

            try {
                val confidence = eng.processAudioChunk(samples)
                if (!firstChunkSucceeded) {
                    firstChunkSucceeded = true
                    WakeWordCrashGuard.clearAttemptMarker(this)
                }
                if (confidence >= 1.0f) {
                    isPaused = true
                    audioCapture?.requestStop()
                    mainHandler.post {
                        pauseCapture()
                        Log.i(TAG, "Hey Eve detected & AudioRecord released -> handing off to SpeechRecognizer")
                        dispatchEvent(WakeWordEvent.Detected)
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Native wake-word decode error — shutting down pipeline safely", t)
                isPaused = true
                audioCapture?.requestStop()
                mainHandler.post {
                    failAndStopUnavailable(
                        "Wake-word decoder failed cleanly (${t.message ?: "unexpected error"}). Tap Mic for voice control."
                    )
                }
            }
        }

        return try {
            capture.start()
            audioCapture = capture
            dispatchEvent(WakeWordEvent.Started)
            Log.i(TAG, "Listening for 'Hey Eve'")
            true
        } catch (se: SecurityException) {
            Log.e(TAG, "RECORD_AUDIO permission denied", se)
            WakeWordCrashGuard.clearAttemptMarker(this)
            dispatchEvent(WakeWordEvent.Error("Microphone permission denied"))
            stopForegroundCompat()
            stopSelf()
            false
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord start failed: ${e.message}", e)
            WakeWordCrashGuard.clearAttemptMarker(this)
            dispatchEvent(WakeWordEvent.Error("Microphone unavailable: ${e.message}"))
            stopForegroundCompat()
            stopSelf()
            false
        }
    }

    private fun failAndStopUnavailable(reason: String) {
        WakeWordSettings(this).isAlwaysOnEnabled = false
        WakeWordCrashGuard.markUnavailable(this, reason)
        isPaused = true
        runCatching { audioCapture?.stop() }
        audioCapture = null
        runCatching { engine?.release() }
        engine = null
        releaseWakeLock()
        dispatchEvent(WakeWordEvent.Unavailable(reason))
        stopForegroundCompat()
        stopSelf()
    }

    private fun pauseCapture() {
        isPaused = true
        audioCapture?.stop()
        audioCapture = null
        WakeWordCrashGuard.clearAttemptMarker(this)
        Log.d(TAG, "Capture paused — mic released")
    }

    private fun resumeCapture() {
        if (!WakeWordSettings(this).isAlwaysOnEnabled) {
            Log.d(TAG, "Always-on disabled — ignoring resume and stopping")
            stopForegroundCompat()
            stopSelf()
            return
        }
        Log.d(TAG, "Resuming wake word capture")
        acquireWakeLock()
        engine?.reset()
        if (!startListening()) {
            stopSelf()
        }
    }

    private fun stopCaptureAndEngine() {
        isPaused = true
        runCatching { audioCapture?.stop() }
        audioCapture = null
        runCatching { engine?.release() }
        engine = null
        dispatchEvent(WakeWordEvent.Stopped)
    }

    private fun dispatchEvent(event: WakeWordEvent) {
        if (isIsolatedWakeWordProcess()) {
            val intent = Intent(ACTION_WAKEWORD_IPC_EVENT).apply {
                setPackage(packageName)
                when (event) {
                    is WakeWordEvent.Started -> putExtra(EXTRA_EVENT_TYPE, EVENT_STARTED)
                    is WakeWordEvent.Stopped -> putExtra(EXTRA_EVENT_TYPE, EVENT_STOPPED)
                    is WakeWordEvent.Detected -> putExtra(EXTRA_EVENT_TYPE, EVENT_DETECTED)
                    is WakeWordEvent.MicLevelChanged -> {
                        putExtra(EXTRA_EVENT_TYPE, EVENT_MIC_LEVEL)
                        putExtra(EXTRA_RMS, event.rms)
                    }
                    is WakeWordEvent.Error -> {
                        putExtra(EXTRA_EVENT_TYPE, EVENT_ERROR)
                        putExtra(EXTRA_MESSAGE, event.message)
                    }
                    is WakeWordEvent.Unavailable -> {
                        putExtra(EXTRA_EVENT_TYPE, EVENT_UNAVAILABLE)
                        putExtra(EXTRA_MESSAGE, event.reason)
                    }
                }
            }
            runCatching { sendBroadcast(intent) }
                .onFailure { Log.w(TAG, "Failed to send wake-word IPC broadcast: ${it.message}") }
        } else {
            WakeWordManager.emitEvent(event)
        }
    }
}

package com.eve.assistant.wakeword

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "WakeWordManager"

/**
 * Singleton coordinator for the isolated [WakeWordService] (`:wakeword` process).
 *
 * Exposes:
 * - [state]: current [WakeWordState] observed by ViewModels / UI.
 * - [events]: raw [WakeWordEvent] flow bridged safely across process boundaries.
 * - [unavailableReason]: persisted diagnostic if model validation or native runtime failed.
 */
object WakeWordManager {

    private val _state = MutableStateFlow(WakeWordState.IDLE)
    val state: StateFlow<WakeWordState> = _state.asStateFlow()

    private val _unavailableReason = MutableStateFlow<String?>(null)
    val unavailableReason: StateFlow<String?> = _unavailableReason.asStateFlow()

    private val _events = MutableSharedFlow<WakeWordEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<WakeWordEvent> = _events.asSharedFlow()

    @Volatile private var receiverRegistered = false
    @Volatile private var isServiceBound = false
    private var appContextRef: Context? = null

    private val ipcReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != WakeWordService.ACTION_WAKEWORD_IPC_EVENT) return
            val event = when (intent.getStringExtra(WakeWordService.EXTRA_EVENT_TYPE)) {
                WakeWordService.EVENT_STARTED -> WakeWordEvent.Started
                WakeWordService.EVENT_STOPPED -> WakeWordEvent.Stopped
                WakeWordService.EVENT_DETECTED -> WakeWordEvent.Detected
                WakeWordService.EVENT_MIC_LEVEL -> WakeWordEvent.MicLevelChanged(
                    intent.getFloatExtra(WakeWordService.EXTRA_RMS, 0f)
                )
                WakeWordService.EVENT_ERROR -> WakeWordEvent.Error(
                    intent.getStringExtra(WakeWordService.EXTRA_MESSAGE) ?: "Wake-word error"
                )
                WakeWordService.EVENT_UNAVAILABLE -> WakeWordEvent.Unavailable(
                    intent.getStringExtra(WakeWordService.EXTRA_MESSAGE) ?: "Wake-word unavailable"
                )
                else -> return
            }
            emitEvent(event)
        }
    }

    private val serviceWatchdogConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            isServiceBound = true
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            isServiceBound = false
            val ctx = appContextRef ?: return
            // Only treat unexpected process disconnect as fatal if we were starting or listening
            val current = _state.value
            if (current == WakeWordState.STARTING || current == WakeWordState.LISTENING) {
                Log.e(TAG, "Isolated :wakeword process disconnected unexpectedly while $current")
                val reason = WakeWordCrashGuard.checkAndLatchUnresolvedCrash(ctx)
                    ?: "Wake-word process terminated unexpectedly. Always-on listening disabled; manual mic stays active."
                WakeWordCrashGuard.markUnavailable(ctx, reason)
                WakeWordSettings(ctx).isAlwaysOnEnabled = false
                emitEvent(WakeWordEvent.Unavailable(reason))
            }
        }

        override fun onBindingDied(name: ComponentName?) {
            onServiceDisconnected(name)
        }
    }

    fun emitEvent(event: WakeWordEvent) {
        onServiceEvent(event)
        _events.tryEmit(event)
    }

    /**
     * Checks whether a persisted unavailability flag or prior `:wakeword` native crash
     * occurred and synchronizes [state] / [unavailableReason] without starting the service.
     */
    fun refreshAvailability(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        ensureReceiverRegistered(appCtx)
        val latched = WakeWordCrashGuard.checkAndLatchUnresolvedCrash(appCtx)
        if (latched != null) {
            _unavailableReason.value = latched
            _state.value = WakeWordState.UNAVAILABLE
            WakeWordSettings(appCtx).isAlwaysOnEnabled = false
        }
    }

    /**
     * Explicit user-initiated re-check of KWS model assets (clears previous latch and validates).
     * Never triggered automatically to prevent native crash loops.
     */
    fun recheckAvailability(context: Context): WakeWordValidationResult {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        WakeWordCrashGuard.clearUnavailableForUserRecheck(appCtx)
        val validation = WakeWordModelValidator.validateFromAssets(appCtx.assets)
        when (validation) {
            is WakeWordValidationResult.Valid -> {
                _unavailableReason.value = null
                _state.value = WakeWordState.IDLE
            }
            is WakeWordValidationResult.Invalid -> {
                WakeWordCrashGuard.markUnavailable(appCtx, validation.reason)
                WakeWordSettings(appCtx).isAlwaysOnEnabled = false
                emitEvent(WakeWordEvent.Unavailable(validation.reason))
            }
        }
        return validation
    }

    fun startListening(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        ensureReceiverRegistered(appCtx)

        val priorCrashOrUnavailable = WakeWordCrashGuard.checkAndLatchUnresolvedCrash(appCtx)
        if (priorCrashOrUnavailable != null) {
            Log.w(TAG, "Blocking WakeWordService start — wake-word unavailable: $priorCrashOrUnavailable")
            WakeWordSettings(appCtx).isAlwaysOnEnabled = false
            emitEvent(WakeWordEvent.Unavailable(priorCrashOrUnavailable))
            return
        }

        // Preflight validate assets in Kotlin before launching native :wakeword process
        val validation = WakeWordModelValidator.validateFromAssets(appCtx.assets)
        if (validation is WakeWordValidationResult.Invalid) {
            Log.w(TAG, "Preflight KWS validation failed — blocking native launch: ${validation.reason}")
            WakeWordCrashGuard.markUnavailable(appCtx, validation.reason)
            WakeWordSettings(appCtx).isAlwaysOnEnabled = false
            emitEvent(WakeWordEvent.Unavailable(validation.reason))
            return
        }

        val hasMicPermission = ContextCompat.checkSelfPermission(
            appCtx,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasMicPermission) {
            Log.w(TAG, "Cannot start WakeWordService — RECORD_AUDIO not granted")
            WakeWordSettings(appCtx).isAlwaysOnEnabled = false
            emitEvent(
                WakeWordEvent.Error("Microphone permission is required for Always-On Listening")
            )
            return
        }

        Log.d(TAG, "startListening requested")
        _state.value = WakeWordState.STARTING
        try {
            val useNs = runCatching {
                com.eve.assistant.data.local.AssistantPreferencesManager.get(appCtx)
                    .preferences.value.isNoiseSuppressionEnabled
            }.getOrDefault(true)
            val intent = Intent(appCtx, WakeWordService::class.java).apply {
                putExtra(WakeWordService.EXTRA_SENSITIVITY_SCORE, WakeWordSettings(appCtx).sensitivityScore)
                putExtra(WakeWordService.EXTRA_NOISE_SUPPRESSION, useNs)
            }
            ContextCompat.startForegroundService(appCtx, intent)
            runCatching {
                if (!isServiceBound) {
                    appCtx.bindService(intent, serviceWatchdogConnection, 0)
                }
            }
        } catch (e: Exception) {
            val message = if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is ForegroundServiceStartNotAllowedException
            ) {
                "Android 15 restricts starting microphone services from background. Please open EVE to start listening."
            } else {
                "Failed to start wake-word service: ${e.message}"
            }
            Log.e(TAG, message, e)
            WakeWordSettings(appCtx).isAlwaysOnEnabled = false
            emitEvent(WakeWordEvent.Error(message))
        }
    }

    fun stopListening(context: Context) {
        val appCtx = context.applicationContext
        Log.d(TAG, "stopListening requested")
        WakeWordSettings(appCtx).isAlwaysOnEnabled = false
        unbindWatchdog(appCtx)
        try {
            appCtx.stopService(Intent(appCtx, WakeWordService::class.java))
        } catch (e: Exception) {
            Log.w(TAG, "stopService warning: ${e.message}")
        }
        if (_state.value != WakeWordState.UNAVAILABLE) {
            _state.value = WakeWordState.IDLE
        }
    }

    /**
     * Pause microphone capture so [SpeechRecognitionManager] can own the mic.
     * No-op if the service is not actively listening.
     */
    fun pauseForSpeechRecognition(context: Context) {
        if (_state.value != WakeWordState.LISTENING) return
        val appCtx = context.applicationContext
        Log.d(TAG, "Pausing WakeWordService for SpeechRecognizer")
        _state.value = WakeWordState.PAUSED
        try {
            val intent = Intent(appCtx, WakeWordService::class.java).apply {
                action = WakeWordService.ACTION_PAUSE
            }
            appCtx.startService(intent)
        } catch (e: Exception) {
            Log.w(TAG, "pauseForSpeechRecognition warning: ${e.message}")
        }
    }

    /**
     * Resume wake word capture after TTS/recognition finishes and mic is free.
     * No-op unless Always-On Listening is enabled and currently paused/detected.
     */
    fun resumeAfterSpeech(context: Context) {
        val appCtx = context.applicationContext
        if (WakeWordCrashGuard.isUnavailable(appCtx) || _state.value == WakeWordState.UNAVAILABLE) return
        if (!WakeWordSettings(appCtx).isAlwaysOnEnabled) return
        if (_state.value != WakeWordState.PAUSED && _state.value != WakeWordState.DETECTED) return

        Log.d(TAG, "Resuming WakeWordService after speech/TTS")
        _state.value = WakeWordState.LISTENING
        try {
            val intent = Intent(appCtx, WakeWordService::class.java).apply {
                action = WakeWordService.ACTION_RESUME
            }
            appCtx.startService(intent)
        } catch (e: Exception) {
            Log.w(TAG, "resumeAfterSpeech warning: ${e.message}")
            emitEvent(
                WakeWordEvent.Error("Could not resume wake word service: ${e.message}")
            )
        }
    }

    /** Update state from service events — called by VoiceSessionManager and unit tests. */
    fun onServiceEvent(event: WakeWordEvent) {
        _state.value = when (event) {
            is WakeWordEvent.Started -> {
                _unavailableReason.value = null
                WakeWordState.LISTENING
            }
            is WakeWordEvent.Stopped -> {
                if (_state.value == WakeWordState.UNAVAILABLE) WakeWordState.UNAVAILABLE else WakeWordState.IDLE
            }
            is WakeWordEvent.Detected -> WakeWordState.DETECTED
            is WakeWordEvent.Error -> WakeWordState.ERROR
            is WakeWordEvent.Unavailable -> {
                _unavailableReason.value = event.reason
                appContextRef?.let { unbindWatchdog(it) }
                WakeWordState.UNAVAILABLE
            }
            is WakeWordEvent.MicLevelChanged -> _state.value
        }
    }

    private fun ensureReceiverRegistered(appCtx: Context) {
        if (receiverRegistered) return
        synchronized(this) {
            if (receiverRegistered) return
            runCatching {
                val filter = IntentFilter(WakeWordService.ACTION_WAKEWORD_IPC_EVENT)
                ContextCompat.registerReceiver(
                    appCtx,
                    ipcReceiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                receiverRegistered = true
            }.onFailure {
                Log.w(TAG, "Could not register wake-word IPC receiver: ${it.message}")
            }
        }
    }

    private fun unbindWatchdog(appCtx: Context) {
        if (!isServiceBound) return
        isServiceBound = false
        runCatching { appCtx.unbindService(serviceWatchdogConnection) }
    }

    internal fun resetForTesting() {
        _unavailableReason.value = null
        _state.value = WakeWordState.IDLE
    }
}

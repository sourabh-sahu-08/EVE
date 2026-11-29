package com.eve.assistant.wakeword

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "WakeWordManager"

/**
 * Singleton coordinator for the [WakeWordService] lifecycle.
 *
 * Exposes:
 * - [state]: current [WakeWordState] observed by ViewModels / UI.
 * - [events]: raw [WakeWordEvent] flow from the service and manager.
 */
object WakeWordManager {

    private val _state = MutableStateFlow(WakeWordState.IDLE)
    val state: StateFlow<WakeWordState> = _state.asStateFlow()

    val events get() = WakeWordService.events

    fun startListening(context: Context) {
        val appCtx = context.applicationContext
        val hasMicPermission = ContextCompat.checkSelfPermission(
            appCtx,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasMicPermission) {
            Log.w(TAG, "Cannot start WakeWordService — RECORD_AUDIO not granted")
            WakeWordSettings(appCtx).isAlwaysOnEnabled = false
            _state.value = WakeWordState.ERROR
            WakeWordService.emitEvent(
                WakeWordEvent.Error("Microphone permission is required for Always-On Listening")
            )
            return
        }

        Log.d(TAG, "startListening requested")
        _state.value = WakeWordState.STARTING
        try {
            val intent = Intent(appCtx, WakeWordService::class.java)
            ContextCompat.startForegroundService(appCtx, intent)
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
            _state.value = WakeWordState.ERROR
            WakeWordService.emitEvent(WakeWordEvent.Error(message))
        }
    }

    fun stopListening(context: Context) {
        val appCtx = context.applicationContext
        Log.d(TAG, "stopListening requested")
        WakeWordSettings(appCtx).isAlwaysOnEnabled = false
        try {
            appCtx.stopService(Intent(appCtx, WakeWordService::class.java))
        } catch (e: Exception) {
            Log.w(TAG, "stopService warning: ${e.message}")
        }
        _state.value = WakeWordState.IDLE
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
            _state.value = WakeWordState.ERROR
            WakeWordService.emitEvent(
                WakeWordEvent.Error("Could not resume wake word service: ${e.message}")
            )
        }
    }

    /** Update state from service events — called by VoiceSessionManager. */
    fun onServiceEvent(event: WakeWordEvent) {
        _state.value = when (event) {
            is WakeWordEvent.Started         -> WakeWordState.LISTENING
            is WakeWordEvent.Stopped         -> WakeWordState.IDLE
            is WakeWordEvent.Detected        -> WakeWordState.DETECTED
            is WakeWordEvent.Error           -> WakeWordState.ERROR
            is WakeWordEvent.MicLevelChanged -> _state.value
        }
    }
}

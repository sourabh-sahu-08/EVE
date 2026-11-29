package com.eve.assistant.ui.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.eve.assistant.audio.TextToSpeechEngine
import com.eve.assistant.audio.TextToSpeechManager
import com.eve.assistant.audio.TtsEvent
import com.eve.assistant.wakeword.WakeWordEvent
import com.eve.assistant.wakeword.WakeWordManager
import com.eve.assistant.wakeword.WakeWordSettings
import com.eve.assistant.wakeword.WakeWordState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * ViewModel managing global assistant settings, voice tuning, and privacy controls.
 * Interfaces with TextToSpeechEngine to tune synthesis rate, pitch, and voice profile in real-time.
 * Phase 4: wires WakeWordManager to control the always-on foreground service.
 */
class SettingsViewModel(
    private var ttsManager: TextToSpeechEngine? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private var ttsJob: Job? = null
    private var appContext: Context? = null

    init {
        ttsManager?.let { bindTtsManager(it) }
        WakeWordManager.state
            .onEach { state ->
                _uiState.update { current ->
                    val enabled = when (state) {
                        WakeWordState.LISTENING,
                        WakeWordState.STARTING,
                        WakeWordState.DETECTED,
                        WakeWordState.PAUSED -> true
                        WakeWordState.ERROR -> false
                        WakeWordState.IDLE -> {
                            appContext?.let { WakeWordSettings(it).isAlwaysOnEnabled } ?: current.isWakeWordEnabled
                        }
                    }
                    current.copy(
                        wakeWordState = state,
                        isWakeWordEnabled = enabled
                    )
                }
            }
            .launchIn(viewModelScope)

        WakeWordManager.events
            .onEach { event ->
                if (event is WakeWordEvent.Error) {
                    _uiState.update {
                        it.copy(
                            wakeWordError = event.message,
                            isWakeWordEnabled = false
                        )
                    }
                } else if (event is WakeWordEvent.Started) {
                    _uiState.update { it.copy(wakeWordError = null) }
                }
            }
            .launchIn(viewModelScope)
    }

    fun attachContext(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (ttsManager == null) {
            val tm = TextToSpeechManager(ctx)
            ttsManager = tm
            bindTtsManager(tm)
        }
        refreshPermissions(ctx)
        val settings = WakeWordSettings(ctx)
        _uiState.update {
            it.copy(
                isWakeWordEnabled = settings.isAlwaysOnEnabled,
                wakeWordState = WakeWordManager.state.value
            )
        }
    }

    fun refreshPermissions(context: Context) {
        val micGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        _uiState.update {
            it.copy(
                isMicPermissionGranted = micGranted,
                isNotificationPermissionGranted = notifGranted
            )
        }
    }

    fun setTtsManager(manager: TextToSpeechEngine) {
        ttsJob?.cancel()
        ttsManager = manager
        bindTtsManager(manager)
    }

    private fun bindTtsManager(tm: TextToSpeechEngine) {
        ttsJob?.cancel()
        ttsJob = viewModelScope.launch {
            tm.events.collect { event ->
                when (event) {
                    is TtsEvent.Started -> _uiState.update { it.copy(isSpeakingTest = true) }
                    is TtsEvent.Done, is TtsEvent.Error -> _uiState.update { it.copy(isSpeakingTest = false) }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Phase 4: Wake word always-on control
    // -------------------------------------------------------------------------

    fun setWakeWordEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isWakeWordEnabled = enabled, wakeWordError = null) }
        val ctx = appContext ?: return
        WakeWordSettings(ctx).isAlwaysOnEnabled = enabled
        if (enabled) {
            WakeWordManager.startListening(ctx)
        } else {
            WakeWordManager.stopListening(ctx)
        }
    }

    fun onWakeWordPermissionDenied() {
        appContext?.let { WakeWordSettings(it).isAlwaysOnEnabled = false }
        _uiState.update {
            it.copy(
                isWakeWordEnabled = false,
                isMicPermissionGranted = false,
                wakeWordState = WakeWordState.ERROR,
                wakeWordError = "Microphone permission is required for Always-On \"Hey Eve\" detection."
            )
        }
    }

    fun clearWakeWordError() {
        _uiState.update { it.copy(wakeWordError = null) }
    }

    // -------------------------------------------------------------------------

    fun setHapticFeedbackEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isHapticFeedbackEnabled = enabled) }
    }

    fun setFloatingOverlayEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isFloatingOverlayEnabled = enabled) }
    }

    fun setContinuousListeningEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isContinuousListeningEnabled = enabled) }
    }

    fun selectVoice(voice: VoicePersonality) {
        _uiState.update { it.copy(selectedVoice = voice) }
        ttsManager?.setVoicePersonality(voice)
    }

    fun setSpeechRate(rate: Float) {
        _uiState.update { it.copy(speechRate = rate) }
        ttsManager?.setSpeechRate(rate)
    }

    fun setPitchMultiplier(pitch: Float) {
        _uiState.update { it.copy(pitchMultiplier = pitch) }
        ttsManager?.setPitch(pitch)
    }

    fun setNoiseSuppressionEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isNoiseSuppressionEnabled = enabled) }
    }

    fun setCloudSyncEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isCloudSyncEnabled = enabled) }
    }

    fun setAnonymousTelemetryEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isAnonymousTelemetryEnabled = enabled) }
    }

    fun setMicPermissionGranted(granted: Boolean) {
        _uiState.update { it.copy(isMicPermissionGranted = granted) }
    }

    fun testVoiceSynthesis() {
        ttsManager?.speakTestUtterance()
    }

    fun stopVoiceSynthesis() {
        ttsManager?.stop()
        _uiState.update { it.copy(isSpeakingTest = false) }
    }

    fun resetToDefaults() {
        appContext?.let { WakeWordManager.stopListening(it) }
        _uiState.value = SettingsUiState()
        ttsManager?.setSpeechRate(1.0f)
        ttsManager?.setPitch(1.0f)
        ttsManager?.setVoicePersonality(VoicePersonality.NOVA)
    }

    override fun onCleared() {
        super.onCleared()
        ttsJob?.cancel()
        ttsManager?.shutdown()
        ttsManager = null
    }
}

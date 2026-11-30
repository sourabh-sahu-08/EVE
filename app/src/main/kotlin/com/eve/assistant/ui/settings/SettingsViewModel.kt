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
import com.eve.assistant.data.local.SharedPreferencesConversationMemoryStore
import com.eve.assistant.data.api.BackendConnectionSettings
import com.eve.assistant.data.local.SharedPreferencesSemanticMemoryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.eve.assistant.tools.SharedPreferencesNotesStore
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
    private var semanticMemory: SharedPreferencesSemanticMemoryStore? = null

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
        val backend = BackendConnectionSettings(ctx)
        semanticMemory = SharedPreferencesSemanticMemoryStore(ctx)
        _uiState.update {
            it.copy(
                isWakeWordEnabled = settings.isAlwaysOnEnabled,
                wakeWordState = WakeWordManager.state.value,
                backendUrl = backend.baseUrl,
                backendKey = backend.apiKey,
                memories = semanticMemory?.all().orEmpty()
            )
        }
    }

    fun setMemoryDraft(value: String) { _uiState.update { it.copy(memoryDraft = value) } }
    fun editMemory(id: String) { semanticMemory?.all()?.firstOrNull { it.id == id }?.let { m -> _uiState.update { it.copy(memoryDraft = m.text, editingMemoryId = id) } } }
    fun saveMemory() {
        val text = _uiState.value.memoryDraft.trim(); if (text.isBlank()) return
        val store = semanticMemory ?: return
        val id = _uiState.value.editingMemoryId
        if (id == null) store.save(text) else store.edit(id, text)
        _uiState.update { it.copy(memoryDraft = "", editingMemoryId = null, memories = store.all()) }
    }
    fun deleteMemory(id: String) { semanticMemory?.let { it.delete(id); _uiState.update { s -> s.copy(memories = it.all(), editingMemoryId = null, memoryDraft = "") } } }
    fun clearMemories() { semanticMemory?.let { it.clear(); _uiState.update { s -> s.copy(memories = emptyList(), editingMemoryId = null, memoryDraft = "") } } }
    fun exportedMemories(): String = semanticMemory?.exportText().orEmpty()

    fun updateBackendUrl(value: String) { _uiState.update { it.copy(backendUrl = value) } }
    fun updateBackendKey(value: String) { _uiState.update { it.copy(backendKey = value) } }
    fun checkBackend() {
        val ctx = appContext ?: return
        val url = _uiState.value.backendUrl.trim().trimEnd('/')
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            _uiState.update { it.copy(backendStatus = "Enter a valid HTTP(S) URL") }; return
        }
        val debugBuild = (ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (url.startsWith("http://") && (!isAllowedDevelopmentHttp(url) || (!debugBuild && !url.contains("127.0.0.1") && !url.contains("localhost")))) {
            _uiState.update { it.copy(backendStatus = "HTTP is limited to loopback or private LAN addresses") }; return
        }
        val settings = BackendConnectionSettings(ctx).apply { baseUrl = url; apiKey = _uiState.value.backendKey }
        _uiState.update { it.copy(backendStatus = "Checking…") }
        viewModelScope.launch {
            val status = withContext(Dispatchers.IO) { settings.checkConnection() }
            _uiState.update { it.copy(backendStatus = status) }
        }
    }

    private fun isAllowedDevelopmentHttp(url: String): Boolean {
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return false
        return host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2" ||
            host.startsWith("10.") || host.startsWith("192.168.") ||
            host.matches(Regex("172\\.(1[6-9]|2[0-9]|3[01])\\..*"))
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
        appContext?.let { ctx ->
            WakeWordManager.stopListening(ctx)
            SharedPreferencesConversationMemoryStore(ctx).clearAll()
            SharedPreferencesNotesStore(ctx).clear()
        }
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

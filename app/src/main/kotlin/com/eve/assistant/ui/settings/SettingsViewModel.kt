package com.eve.assistant.ui.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.eve.assistant.audio.TextToSpeechEngine
import com.eve.assistant.audio.TextToSpeechManager
import com.eve.assistant.audio.TtsEvent
import com.eve.assistant.data.api.BackendConnectionSettings
import com.eve.assistant.data.local.AssistantLanguage
import com.eve.assistant.data.local.AssistantPreferencesManager
import com.eve.assistant.data.local.AssistantPreferencesStore
import com.eve.assistant.data.local.InMemoryAssistantPreferencesStore
import com.eve.assistant.data.local.ResponseStyle
import com.eve.assistant.data.local.SharedPreferencesConversationMemoryStore
import com.eve.assistant.data.local.SharedPreferencesSemanticMemoryStore
import com.eve.assistant.tools.AndroidReminderScheduler
import com.eve.assistant.tools.SharedPreferencesNotesStore
import com.eve.assistant.wakeword.WakeWordEvent
import com.eve.assistant.wakeword.WakeWordManager
import com.eve.assistant.wakeword.WakeWordSettings
import com.eve.assistant.wakeword.WakeWordState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ViewModel managing global assistant settings, voice tuning, language/style preferences,
 * and privacy/data lifecycle controls backed by a shared [AssistantPreferencesStore].
 */
class SettingsViewModel(
    private var ttsManager: TextToSpeechEngine? = null,
    private var preferencesStore: AssistantPreferencesStore = InMemoryAssistantPreferencesStore()
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private var ttsJob: Job? = null
    private var prefsJob: Job? = null
    private var appContext: Context? = null
    private var semanticMemory: SharedPreferencesSemanticMemoryStore? = null

    init {
        ttsManager?.let { bindTtsManager(it) }
        bindPreferencesStore(preferencesStore)

        WakeWordManager.state
            .onEach { state ->
                _uiState.update { current ->
                    val enabled = when (state) {
                        WakeWordState.LISTENING,
                        WakeWordState.STARTING,
                        WakeWordState.DETECTED,
                        WakeWordState.PAUSED -> true
                        WakeWordState.ERROR,
                        WakeWordState.UNAVAILABLE -> false
                        WakeWordState.IDLE -> {
                            appContext?.let { WakeWordSettings(it).isAlwaysOnEnabled } ?: current.isWakeWordEnabled
                        }
                    }
                    current.copy(
                        wakeWordState = state,
                        isWakeWordEnabled = enabled,
                        wakeWordError = if (state == WakeWordState.UNAVAILABLE) {
                            WakeWordManager.unavailableReason.value ?: current.wakeWordError
                        } else {
                            current.wakeWordError
                        }
                    )
                }
            }
            .launchIn(viewModelScope)

        WakeWordManager.events
            .onEach { event ->
                when (event) {
                    is WakeWordEvent.Error -> _uiState.update {
                        it.copy(
                            wakeWordError = event.message,
                            isWakeWordEnabled = false
                        )
                    }
                    is WakeWordEvent.Unavailable -> _uiState.update {
                        it.copy(
                            wakeWordError = event.reason,
                            isWakeWordEnabled = false
                        )
                    }
                    is WakeWordEvent.Started -> _uiState.update {
                        it.copy(wakeWordError = null)
                    }
                    else -> Unit
                }
            }
            .launchIn(viewModelScope)
    }

    fun attachContext(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        val sharedStore = AssistantPreferencesManager.get(ctx)
        if (preferencesStore !== sharedStore) {
            preferencesStore = sharedStore
            bindPreferencesStore(sharedStore)
        }
        if (ttsManager == null) {
            val tm = TextToSpeechManager(ctx)
            ttsManager = tm
            bindTtsManager(tm)
            applyPrefsToTts(sharedStore.preferences.value)
        }
        refreshPermissions(ctx)
        WakeWordManager.refreshAvailability(ctx)
        val settings = WakeWordSettings(ctx)
        val backend = BackendConnectionSettings(ctx)
        semanticMemory = SharedPreferencesSemanticMemoryStore(ctx)
        _uiState.update {
            it.copy(
                isWakeWordEnabled = settings.isAlwaysOnEnabled && WakeWordManager.state.value != WakeWordState.UNAVAILABLE,
                wakeWordState = WakeWordManager.state.value,
                wakeWordError = WakeWordManager.unavailableReason.value ?: it.wakeWordError,
                backendUrl = backend.baseUrl,
                backendKey = backend.apiKey,
                memories = semanticMemory?.all().orEmpty()
            )
        }
    }

    private fun bindPreferencesStore(store: AssistantPreferencesStore) {
        prefsJob?.cancel()
        prefsJob = store.preferences
            .onEach { prefs ->
                _uiState.update {
                    it.copy(
                        selectedVoice = prefs.selectedVoice,
                        speechRate = prefs.speechRate,
                        pitchMultiplier = prefs.pitchMultiplier,
                        isNoiseSuppressionEnabled = prefs.isNoiseSuppressionEnabled,
                        isHapticFeedbackEnabled = prefs.isHapticFeedbackEnabled,
                        isContinuousListeningEnabled = prefs.isContinuousListeningEnabled,
                        isFloatingOverlayEnabled = prefs.isFloatingOverlayEnabled,
                        language = prefs.language,
                        responseStyle = prefs.responseStyle,
                        allowCloudMemorySharing = prefs.allowCloudMemorySharing
                    )
                }
                applyPrefsToTts(prefs)
            }
            .launchIn(viewModelScope)
    }

    private fun applyPrefsToTts(prefs: com.eve.assistant.data.local.AssistantPreferences) {
        ttsManager?.setVoicePersonality(prefs.selectedVoice)
        ttsManager?.setSpeechRate(prefs.speechRate)
        ttsManager?.setPitch(prefs.pitchMultiplier)
        ttsManager?.setLanguage(prefs.language.tag)
    }

    fun setMemoryDraft(value: String) { _uiState.update { it.copy(memoryDraft = value) } }
    fun editMemory(id: String) { semanticMemory?.all()?.firstOrNull { it.id == id }?.let { m -> _uiState.update { it.copy(memoryDraft = m.text, editingMemoryId = id) } } }
    fun saveMemory() {
        val text = _uiState.value.memoryDraft.trim()
        if (text.isBlank()) return
        if (com.eve.assistant.data.local.SensitiveMemoryGuard.isSensitive(text)) {
            _uiState.update {
                it.copy(
                    privacyStatusMessage = "Passwords, API keys, tokens, and financial numbers cannot be stored in personal memory."
                )
            }
            return
        }
        val store = semanticMemory ?: return
        val id = _uiState.value.editingMemoryId
        val result = runCatching {
            if (id == null) store.save(text) else store.edit(id, text)
            store.all()
        }
        result.fold(
            onSuccess = { items ->
                _uiState.update { it.copy(memoryDraft = "", editingMemoryId = null, memories = items) }
            },
            onFailure = { err ->
                _uiState.update {
                    it.copy(privacyStatusMessage = err.localizedMessage ?: "Unable to save memory securely.")
                }
            }
        )
    }
    fun deleteMemory(id: String) { semanticMemory?.let { it.delete(id); _uiState.update { s -> s.copy(memories = it.all(), editingMemoryId = null, memoryDraft = "") } } }
    fun clearMemories() { semanticMemory?.let { it.clear(); _uiState.update { s -> s.copy(memories = emptyList(), editingMemoryId = null, memoryDraft = "") } } }
    fun exportedMemories(): String = semanticMemory?.exportText().orEmpty()

    fun exportAllLocalData(): String {
        val ctx = appContext ?: return exportedMemories()
        val sections = mutableListOf<String>()
        val memoriesText = SharedPreferencesSemanticMemoryStore(ctx).exportText()
        if (memoriesText.isNotBlank()) {
            sections.add("=== Approved Memories ===\n$memoriesText")
        }
        val notes = SharedPreferencesNotesStore(ctx).getAll()
        if (notes.isNotEmpty()) {
            sections.add("=== Local Notes ===\n" + notes.joinToString("\n") { "- [${it.createdAt}] ${it.content}" })
        }
        val history = SharedPreferencesConversationMemoryStore(ctx).exportAsText()
        if (history.isNotBlank()) {
            sections.add("=== Conversation History ===\n$history")
        }
        val reminders = AndroidReminderScheduler(ctx).all()
        if (reminders.isNotEmpty()) {
            sections.add("=== Scheduled Reminders ===\n" + reminders.joinToString("\n") { "- ${it.text}" })
        }
        return if (sections.isEmpty()) "No local user data stored." else sections.joinToString("\n\n")
    }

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
        fun granted(perm: String) = ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

        val micGranted = granted(Manifest.permission.RECORD_AUDIO)
        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            granted(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }
        val contactsGranted = granted(Manifest.permission.READ_CONTACTS)
        val callGranted = granted(Manifest.permission.CALL_PHONE)
        val callLogGranted = granted(Manifest.permission.READ_CALL_LOG)

        _uiState.update {
            it.copy(
                isMicPermissionGranted = micGranted,
                isNotificationPermissionGranted = notifGranted,
                isContactsPermissionGranted = contactsGranted,
                isCallPermissionGranted = callGranted,
                isCallLogPermissionGranted = callLogGranted
            )
        }
    }

    fun setTtsManager(manager: TextToSpeechEngine) {
        ttsJob?.cancel()
        ttsManager = manager
        bindTtsManager(manager)
        applyPrefsToTts(preferencesStore.preferences.value)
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

    fun recheckWakeWordAvailability() {
        val ctx = appContext ?: return
        when (val result = WakeWordManager.recheckAvailability(ctx)) {
            is com.eve.assistant.wakeword.WakeWordValidationResult.Valid -> {
                _uiState.update {
                    it.copy(
                        wakeWordState = WakeWordState.IDLE,
                        wakeWordError = null
                    )
                }
            }
            is com.eve.assistant.wakeword.WakeWordValidationResult.Invalid -> {
                _uiState.update {
                    it.copy(
                        isWakeWordEnabled = false,
                        wakeWordState = WakeWordState.UNAVAILABLE,
                        wakeWordError = result.reason
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------

    fun setHapticFeedbackEnabled(enabled: Boolean) {
        preferencesStore.update { it.copy(isHapticFeedbackEnabled = enabled) }
        _uiState.update { it.copy(isHapticFeedbackEnabled = enabled) }
    }

    fun setFloatingOverlayEnabled(enabled: Boolean) {
        preferencesStore.update { it.copy(isFloatingOverlayEnabled = enabled) }
        _uiState.update { it.copy(isFloatingOverlayEnabled = enabled) }
    }

    fun setContinuousListeningEnabled(enabled: Boolean) {
        preferencesStore.update { it.copy(isContinuousListeningEnabled = enabled) }
        _uiState.update { it.copy(isContinuousListeningEnabled = enabled) }
    }

    fun selectVoice(voice: VoicePersonality) {
        preferencesStore.update { it.copy(selectedVoice = voice) }
        _uiState.update { it.copy(selectedVoice = voice) }
        ttsManager?.setVoicePersonality(voice)
    }

    fun setSpeechRate(rate: Float) {
        val clamped = rate.coerceIn(0.5f, 2.0f)
        preferencesStore.update { it.copy(speechRate = clamped) }
        _uiState.update { it.copy(speechRate = clamped) }
        ttsManager?.setSpeechRate(clamped)
    }

    fun setPitchMultiplier(pitch: Float) {
        val clamped = pitch.coerceIn(0.75f, 1.5f)
        preferencesStore.update { it.copy(pitchMultiplier = clamped) }
        _uiState.update { it.copy(pitchMultiplier = clamped) }
        ttsManager?.setPitch(clamped)
    }

    fun setNoiseSuppressionEnabled(enabled: Boolean) {
        preferencesStore.update { it.copy(isNoiseSuppressionEnabled = enabled) }
        _uiState.update { it.copy(isNoiseSuppressionEnabled = enabled) }
    }

    fun selectLanguage(language: AssistantLanguage) {
        preferencesStore.update { it.copy(language = language) }
        _uiState.update { it.copy(language = language) }
        ttsManager?.setLanguage(language.tag)
    }

    fun selectResponseStyle(style: ResponseStyle) {
        preferencesStore.update { it.copy(responseStyle = style) }
        _uiState.update { it.copy(responseStyle = style) }
    }

    fun setAllowCloudMemorySharing(enabled: Boolean) {
        preferencesStore.update { it.copy(allowCloudMemorySharing = enabled) }
        _uiState.update { it.copy(allowCloudMemorySharing = enabled) }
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
            WakeWordSettings(ctx).isAlwaysOnEnabled = false
            SharedPreferencesConversationMemoryStore(ctx).clearAll()
            SharedPreferencesNotesStore(ctx).clear()
            SharedPreferencesSemanticMemoryStore(ctx).clear()
            AndroidReminderScheduler(ctx).clearAll()
            com.eve.assistant.tasks.TaskOrchestratorProvider.resetAll(ctx)
            BackendConnectionSettings(ctx).apply {
                baseUrl = "http://127.0.0.1:3000"
                apiKey = ""
            }
            com.eve.assistant.notifications.NotificationAssistantStore.resetPreferences(ctx)
            ctx.getSharedPreferences("eve_calling_prefs", Context.MODE_PRIVATE).edit { clear() }
        }
        preferencesStore.reset()
        _uiState.update {
            SettingsUiState(
                privacyStatusMessage = "All local data, saved memories, reminders, history, and preferences cleared."
            )
        }
        ttsManager?.setSpeechRate(1.0f)
        ttsManager?.setPitch(1.0f)
        ttsManager?.setVoicePersonality(VoicePersonality.NOVA)
        ttsManager?.setLanguage(null)
    }

    fun clearPrivacyStatus() {
        _uiState.update { it.copy(privacyStatusMessage = null) }
    }

    override fun onCleared() {
        super.onCleared()
        prefsJob?.cancel()
        ttsJob?.cancel()
        ttsManager?.shutdown()
        ttsManager = null
    }
}

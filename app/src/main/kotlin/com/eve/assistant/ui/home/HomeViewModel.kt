package com.eve.assistant.ui.home

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.eve.assistant.audio.SpeechEngine
import com.eve.assistant.audio.SpeechEvent
import com.eve.assistant.audio.SpeechRecognitionManager
import com.eve.assistant.audio.TextToSpeechEngine
import com.eve.assistant.audio.TextToSpeechManager
import com.eve.assistant.audio.TtsEvent
import com.eve.assistant.data.local.AssistantPreferences
import com.eve.assistant.data.local.AssistantPreferencesManager
import com.eve.assistant.data.local.AssistantPreferencesStore
import com.eve.assistant.data.local.ConversationMemoryStore
import com.eve.assistant.data.local.InMemoryAssistantPreferencesStore
import com.eve.assistant.data.local.InMemoryConversationMemoryStore
import com.eve.assistant.data.local.SemanticMemoryStore
import com.eve.assistant.data.local.SharedPreferencesConversationMemoryStore
import com.eve.assistant.data.local.SharedPreferencesSemanticMemoryStore
import com.eve.assistant.data.model.AiErrorKind
import com.eve.assistant.data.model.AssistantResult
import com.eve.assistant.data.repository.AssistantRepository
import com.eve.assistant.data.repository.DefaultAssistantRepository
import com.eve.assistant.tools.ToolExecutor
import com.eve.assistant.ui.history.HistorySession
import com.eve.assistant.wakeword.VoiceSessionManager
import com.eve.assistant.wakeword.WakeWordManager
import com.eve.assistant.wakeword.WakeWordState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * ViewModel orchestrating real voice interaction (STT and TTS), Phase 5 on-device tools,
 * Phase 3 multi-provider AI routing, Phase 4 wake-word integration, and Phase 6 conversation memory.
 */
class HomeViewModel(
    private var speechManager: SpeechEngine? = null,
    private var ttsManager: TextToSpeechEngine? = null,
    private var assistantRepository: AssistantRepository = DefaultAssistantRepository(),
    private var toolExecutor: ToolExecutor? = null,
    private var memoryStore: ConversationMemoryStore = InMemoryConversationMemoryStore(),
    private var preferencesStore: AssistantPreferencesStore = InMemoryAssistantPreferencesStore(),
    private var semanticMemoryStore: SemanticMemoryStore? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        HomeUiState(
            greeting = resolveGreeting(),
            statusMessage = "Neural Engine Ready"
        )
    )
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    private var speechJob: Job? = null
    private var ttsJob: Job? = null
    private var aiJob: Job? = null
    private var micHandoffJob: Job? = null
    private var prefsJob: Job? = null
    private var continuousListenJob: Job? = null
    private var conversationSummary: String? = null
    private var isTestUtteranceActive: Boolean = false

    private var appContext: Context? = null
    private var voiceSessionManager: VoiceSessionManager? = null

    init {
        speechManager?.let { bindSpeechManager(it) }
        ttsManager?.let { bindTtsManager(it) }
        bindPreferencesStore(preferencesStore)
    }

    /**
     * Attaches speech and TTS managers dynamically from UI context if not injected via constructor.
     */
    fun attachContext(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        assistantRepository.attachContext(ctx)
        if (semanticMemoryStore == null) {
            semanticMemoryStore = SharedPreferencesSemanticMemoryStore(ctx)
        }
        val sharedPrefs = AssistantPreferencesManager.get(ctx)
        if (preferencesStore !== sharedPrefs) {
            preferencesStore = sharedPrefs
            bindPreferencesStore(sharedPrefs)
        }
        if (speechManager == null) {
            val sm = SpeechRecognitionManager(ctx)
            speechManager = sm
            bindSpeechManager(sm)
            _uiState.update { it.copy(isRecognitionAvailable = sm.isAvailable()) }
        }
        if (ttsManager == null) {
            val tm = TextToSpeechManager(ctx)
            ttsManager = tm
            bindTtsManager(tm)
            applyPreferencesToTts(preferencesStore.preferences.value)
        }
        if (voiceSessionManager == null) {
            voiceSessionManager = VoiceSessionManager(
                context = ctx,
                onWakeWordDetected = { startVoiceInteraction() }
            ).also { it.start() }
        }
        if (toolExecutor == null) {
            toolExecutor = ToolExecutor.createAndroidDefault(ctx)
        }
        if (memoryStore is InMemoryConversationMemoryStore) {
            memoryStore = SharedPreferencesConversationMemoryStore(ctx)
        }
    }

    private fun bindPreferencesStore(store: AssistantPreferencesStore) {
        prefsJob?.cancel()
        prefsJob = store.preferences
            .onEach { prefs ->
                applyPreferencesToTts(prefs)
                _uiState.update { it.copy(isHapticFeedbackEnabled = prefs.isHapticFeedbackEnabled) }
            }
            .launchIn(viewModelScope)
    }

    private fun applyPreferencesToTts(prefs: AssistantPreferences) {
        ttsManager?.setVoicePersonality(prefs.selectedVoice)
        ttsManager?.setSpeechRate(prefs.speechRate)
        ttsManager?.setPitch(prefs.pitchMultiplier)
        ttsManager?.setLanguage(prefs.language.tag)
    }

    /**
     * Injects custom or mock engines for unit testing.
     */
    fun setManagers(
        speech: SpeechEngine,
        tts: TextToSpeechEngine,
        repository: AssistantRepository = DefaultAssistantRepository()
    ) {
        speechJob?.cancel()
        ttsJob?.cancel()
        aiJob?.cancel()
        micHandoffJob?.cancel()
        this.speechManager = speech
        this.ttsManager = tts
        this.assistantRepository = repository
        bindSpeechManager(speech)
        bindTtsManager(tts)
    }

    fun setServerUrl(url: String) {
        assistantRepository.setServerUrl(url)
    }

    private fun bindSpeechManager(sm: SpeechEngine) {
        speechJob?.cancel()
        speechJob = viewModelScope.launch {
            sm.events.collect { event ->
                handleSpeechEvent(event)
            }
        }
        _uiState.update { it.copy(isRecognitionAvailable = sm.isAvailable()) }
    }

    private fun bindTtsManager(tm: TextToSpeechEngine) {
        ttsJob?.cancel()
        ttsJob = viewModelScope.launch {
            tm.events.collect { event ->
                handleTtsEvent(event)
            }
        }
    }

    private fun handleSpeechEvent(event: SpeechEvent) {
        when (event) {
            is SpeechEvent.ReadyForSpeech -> {
                _uiState.update {
                    it.copy(
                        eveState = EveState.LISTENING,
                        statusMessage = "Listening... Speak now",
                        errorMessage = null,
                        partialTranscript = null
                    )
                }
            }
            is SpeechEvent.BeginningOfSpeech -> {
                _uiState.update {
                    it.copy(
                        eveState = EveState.LISTENING,
                        statusMessage = "Capturing voice input..."
                    )
                }
            }
            is SpeechEvent.RmsChanged -> {
                _uiState.update {
                    it.copy(audioRmsLevel = event.normalizedLevel)
                }
            }
            is SpeechEvent.PartialResult -> {
                _uiState.update {
                    it.copy(
                        partialTranscript = event.text,
                        statusMessage = "Transcribing voice input..."
                    )
                }
            }
            is SpeechEvent.EndOfSpeech -> {
                _uiState.update {
                    it.copy(
                        eveState = EveState.THINKING,
                        statusMessage = "Routing to neural cloud...",
                        audioRmsLevel = 0f
                    )
                }
            }
            is SpeechEvent.FinalResult -> {
                val transcript = event.text
                val currentTime = formatCurrentTime()
                _uiState.update {
                    it.copy(
                        eveState = EveState.THINKING,
                        statusMessage = "Consulting neural intelligence...",
                        lastUserQuery = transcript,
                        partialTranscript = null,
                        lastInteractionTime = currentTime,
                        audioRmsLevel = 0f,
                        errorMessage = null
                    )
                }
                processAiQuery(transcript)
            }
            is SpeechEvent.Error -> {
                _uiState.update {
                    it.copy(
                        eveState = EveState.ERROR,
                        errorMessage = event.message,
                        statusMessage = "Recognition Error",
                        partialTranscript = null,
                        audioRmsLevel = 0f
                    )
                }
                // Resume wake word listening if enabled so user can try "Hey Eve" again
                voiceSessionManager?.onInteractionComplete()
            }
        }
    }

    fun processAiQuery(query: String) {
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    eveState = EveState.THINKING,
                    statusMessage = "Synthesizing answer..."
                )
            }

            // Phase 5: Route device info, device action, and local notes commands locally first
            val toolResult = toolExecutor?.tryHandle(query)
            if (toolResult != null) {
                val statusLabel = if (toolResult.requiresConfirmation) {
                    "Awaiting confirmation..."
                } else {
                    "Local Tool: ${toolResult.toolId}"
                }

                if (!toolResult.requiresConfirmation && toolResult.toolId != "do_not_remember") {
                    recordExchange(query, toolResult.spokenResponse)
                }

                _uiState.update {
                    it.copy(
                        lastUserQuery = query,
                        lastInteractionTime = formatCurrentTime(),
                        lastEveResponse = toolResult.spokenResponse,
                        activeProvider = "device-tool",
                        activeModel = toolResult.toolId,
                        providerLatencyMs = 0,
                        fallbackCount = 0,
                        statusMessage = statusLabel,
                        errorMessage = null
                    )
                }
                ttsManager?.speak(toolResult.spokenResponse)
                return@launch
            }

            // Personal memories stay local on-device by default and are never included in cloud AI requests
            // unless the user explicitly enables cloud memory sharing in Personal Memory Vault settings.
            val currentPrefs = preferencesStore.preferences.value
            val approvedFacts = if (currentPrefs.allowCloudMemorySharing) {
                semanticMemoryStore?.relevant(query, limit = 3).orEmpty()
            } else {
                emptyList()
            }
            val factContext = if (approvedFacts.isEmpty()) emptyList() else listOf(
                com.eve.assistant.data.model.ChatMessage(
                    role = "system",
                    content = "User-approved persistent facts, use only when relevant: " +
                        approvedFacts.joinToString("; ") { "${it.category.displayName}: ${it.text}" }
                )
            )
            val result = assistantRepository.interact(
                message = query,
                history = factContext + memoryStore.toPromptHistory(maxPairs = 12),
                responseStyle = currentPrefs.responseStyle.apiValue,
                language = currentPrefs.language.name.lowercase(Locale.US).let {
                    when (currentPrefs.language) {
                        com.eve.assistant.data.local.AssistantLanguage.ENGLISH -> "en"
                        com.eve.assistant.data.local.AssistantLanguage.HINDI -> "hi"
                        com.eve.assistant.data.local.AssistantLanguage.AUTO -> "auto"
                    }
                },
                conversationSummary = conversationSummary
            )
            when (result) {
                is AssistantResult.Success -> {
                    val resp = result.response
                    resp.conversationSummary?.let { conversationSummary = it }

                    // Route optional backend-suggested structured action strictly through registered local tools
                    val structuredOutcome = resp.action?.let { toolExecutor?.handleStructuredAction(it) }
                    val finalReplyText = when {
                        structuredOutcome != null -> structuredOutcome.spokenResponse
                        else -> resp.text
                    }
                    if (structuredOutcome == null || !structuredOutcome.requiresConfirmation) {
                        recordExchange(query, finalReplyText)
                    }

                    val providerTag = when {
                        structuredOutcome?.requiresConfirmation == true -> "Awaiting confirmation..."
                        resp.fallbackCount > 0 -> "Fallback: ${resp.provider.uppercase()} (${resp.model})"
                        else -> "Served by ${resp.provider.uppercase()} (${resp.model})"
                    }

                    _uiState.update {
                        it.copy(
                            connectionStatus = ConnectionStatus.CONNECTED,
                            lastEveResponse = finalReplyText,
                            activeProvider = resp.provider,
                            activeModel = resp.model,
                            providerLatencyMs = resp.latencyMs,
                            fallbackCount = resp.fallbackCount,
                            statusMessage = providerTag,
                            errorMessage = null
                        )
                    }

                    // Speak the response aloud via TTS
                    isTestUtteranceActive = false
                    ttsManager?.speak(finalReplyText)
                }
                is AssistantResult.Error -> {
                    val classified = classifyAiError(result)
                    _uiState.update {
                        it.copy(
                            eveState = EveState.ERROR,
                            connectionStatus = classified.connectionStatus,
                            errorMessage = classified.errorMessage,
                            statusMessage = classified.statusMessage,
                            lastEveResponse = classified.spokenMessage
                        )
                    }
                    voiceSessionManager?.onInteractionComplete()
                }
            }
        }
    }

    private fun handleTtsEvent(event: TtsEvent) {
        when (event) {
            is TtsEvent.Started -> {
                _uiState.update {
                    it.copy(
                        eveState = EveState.SPEAKING,
                        statusMessage = "Speaking response..."
                    )
                }
            }
            is TtsEvent.Done -> {
                val shouldContinue = preferencesStore.preferences.value.isContinuousListeningEnabled &&
                    !isTestUtteranceActive &&
                    WakeWordManager.state.value == WakeWordState.IDLE
                isTestUtteranceActive = false

                _uiState.update {
                    it.copy(
                        eveState = EveState.IDLE,
                        statusMessage = "Neural Engine Ready"
                    )
                }
                // Phase 4: resume wake word capture after TTS finishes
                voiceSessionManager?.onInteractionComplete()

                if (shouldContinue && speechManager?.isAvailable() == true) {
                    continuousListenJob?.cancel()
                    continuousListenJob = viewModelScope.launch {
                        delay(350)
                        startVoiceInteraction()
                    }
                }
            }
            is TtsEvent.Error -> {
                _uiState.update {
                    it.copy(
                        eveState = EveState.ERROR,
                        errorMessage = "Speech synthesis error (${event.errorCode})",
                        statusMessage = "TTS Error"
                    )
                }
                voiceSessionManager?.onInteractionComplete()
            }
        }
    }

    /**
     * Primary mic interaction handler.
     * Starts listening, interrupts speech, or cancels active processing based on current state.
     */
    fun onMicClicked(
        hasPermission: Boolean = false,
        onRequestPermission: () -> Unit = {}
    ) {
        when (_uiState.value.eveState) {
            EveState.IDLE -> {
                if (!hasPermission) {
                    onRequestPermission()
                    return
                }
                startVoiceInteraction()
            }
            EveState.LISTENING -> {
                speechManager?.stopListening()
                _uiState.update {
                    it.copy(
                        eveState = EveState.IDLE,
                        statusMessage = "Listening stopped",
                        audioRmsLevel = 0f,
                        partialTranscript = null
                    )
                }
                voiceSessionManager?.onInteractionComplete()
            }
            EveState.THINKING -> {
                aiJob?.cancel()
                micHandoffJob?.cancel()
                speechManager?.cancel()
                _uiState.update {
                    it.copy(
                        eveState = EveState.IDLE,
                        statusMessage = "Processing cancelled",
                        audioRmsLevel = 0f
                    )
                }
                voiceSessionManager?.onInteractionComplete()
            }
            EveState.SPEAKING -> {
                ttsManager?.stop()
                _uiState.update {
                    it.copy(
                        eveState = EveState.IDLE,
                        statusMessage = "Speech interrupted"
                    )
                }
                voiceSessionManager?.onInteractionComplete()
            }
            EveState.ERROR -> {
                _uiState.update {
                    it.copy(
                        eveState = EveState.IDLE,
                        statusMessage = "Neural Engine Ready",
                        errorMessage = null,
                        audioRmsLevel = 0f
                    )
                }
                voiceSessionManager?.onInteractionComplete()
            }
        }
    }

    fun startVoiceInteraction() {
        val sm = speechManager
        if (sm == null || !sm.isAvailable()) {
            _uiState.update {
                it.copy(
                    eveState = EveState.ERROR,
                    statusMessage = "Recognition Unavailable",
                    errorMessage = "Speech recognition service is not available on this device"
                )
            }
            return
        }

        // Interrupt any ongoing TTS or scheduled continuous listening before listening
        continuousListenJob?.cancel()
        ttsManager?.stop()

        _uiState.update {
            it.copy(
                eveState = EveState.LISTENING,
                statusMessage = "Initializing microphone...",
                errorMessage = null,
                partialTranscript = null,
                audioRmsLevel = 0f
            )
        }

        val languageTag = preferencesStore.preferences.value.language.tag
        val ctx = appContext
        if (ctx != null && WakeWordManager.state.value == WakeWordState.LISTENING) {
            // Pause WakeWordService first when user taps mic manually so AudioRecord releases cleanly
            WakeWordManager.pauseForSpeechRecognition(ctx)
            micHandoffJob?.cancel()
            micHandoffJob = viewModelScope.launch {
                delay(120)
                sm.startListening(languageTag)
            }
        } else {
            sm.startListening(languageTag)
        }
    }

    fun onPermissionDenied() {
        _uiState.update {
            it.copy(
                isMicPermissionGranted = false,
                eveState = EveState.ERROR,
                statusMessage = "Permission Required",
                errorMessage = "Microphone access is required for voice interaction. Please grant permission."
            )
        }
    }

    fun onPermissionGranted() {
        _uiState.update {
            it.copy(
                isMicPermissionGranted = true,
                errorMessage = null
            )
        }
        startVoiceInteraction()
    }

    /**
     * Synthesizes an explicitly labelled test utterance to test TTS output.
     */
    fun testTtsSpeech() {
        isTestUtteranceActive = true
        _uiState.update {
            it.copy(
                eveState = EveState.THINKING,
                statusMessage = "Synthesizing test audio..."
            )
        }
        ttsManager?.speakTestUtterance()
    }

    /**
     * Explicit state setter used for testing and UI component inspection.
     */
    fun setEveState(state: EveState) {
        val status = when (state) {
            EveState.IDLE -> "Neural Engine Ready"
            EveState.LISTENING -> "Listening for voice input..."
            EveState.THINKING -> "Synthesizing response..."
            EveState.SPEAKING -> "Streaming audio response..."
            EveState.ERROR -> "Neural stream error encountered"
        }
        val err = if (state == EveState.ERROR) "Speech recognition timed out" else null

        _uiState.update { current ->
            current.copy(
                eveState = state,
                statusMessage = status,
                errorMessage = err,
                audioRmsLevel = if (state == EveState.LISTENING) 0.5f else 0f
            )
        }
    }

    fun retryConnection() {
        _uiState.update {
            it.copy(
                connectionStatus = ConnectionStatus.CONNECTED,
                latencyMs = 24,
                errorMessage = null,
                eveState = EveState.IDLE,
                statusMessage = "Neural Engine Connected"
            )
        }
    }

    /**
     * Cleans up interactive UI-bound sessions when app is backgrounded.
     * Does NOT stop WakeWordService — that persists independently as a foreground service.
     */
    fun onAppBackgrounded() {
        speechManager?.cancel()
        ttsManager?.stop()
        aiJob?.cancel()
        micHandoffJob?.cancel()
        continuousListenJob?.cancel()
        if (_uiState.value.eveState == EveState.LISTENING || _uiState.value.eveState == EveState.SPEAKING) {
            _uiState.update {
                it.copy(
                    eveState = EveState.IDLE,
                    statusMessage = "Neural Engine Ready",
                    audioRmsLevel = 0f
                )
            }
        }
        voiceSessionManager?.onInteractionComplete()
    }

    override fun onCleared() {
        super.onCleared()
        prefsJob?.cancel()
        speechJob?.cancel()
        ttsJob?.cancel()
        aiJob?.cancel()
        micHandoffJob?.cancel()
        continuousListenJob?.cancel()
        voiceSessionManager?.stop()
        speechManager?.destroy()
        ttsManager?.shutdown()
        speechManager = null
        ttsManager = null
    }

    private fun recordExchange(userQuery: String, eveResponse: String) {
        memoryStore.appendSession(
            HistorySession(
                id = UUID.randomUUID().toString(),
                userQuery = userQuery,
                eveResponse = eveResponse,
                timestamp = formatCurrentTime(),
                isFavorite = false,
                createdAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    private fun resolveGreeting(): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when (hour) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            in 17..21 -> "Good evening"
            else -> "Good night"
        }
    }

    private data class ClassifiedAiError(
        val statusMessage: String,
        val errorMessage: String,
        val spokenMessage: String,
        val connectionStatus: ConnectionStatus
    )

    private fun classifyAiError(result: AssistantResult.Error): ClassifiedAiError {
        val cleanMessage = sanitizeSocketDetails(result.message)
        val fallbackSummary = if (result.fallbackHistory.isNotEmpty()) {
            " [" + result.fallbackHistory.joinToString(" -> ") { "${it.provider} (${it.category})" } + "]"
        } else ""

        val resolvedKind = result.errorKind ?: inferErrorKind(result, cleanMessage)

        return when (resolvedKind) {
            AiErrorKind.BACKEND_CONNECTION_ERROR -> ClassifiedAiError(
                statusMessage = "Backend Connection Error",
                errorMessage = cleanMessage,
                spokenMessage = "I cannot connect to the EVE backend server. Please verify the backend is running and ADB reverse is active.",
                connectionStatus = ConnectionStatus.OFFLINE
            )
            AiErrorKind.HTTP_ERROR -> ClassifiedAiError(
                statusMessage = result.httpStatusCode?.let { "Backend HTTP Error ($it)" } ?: "Backend HTTP Error",
                errorMessage = cleanMessage,
                spokenMessage = "The EVE backend returned an HTTP error${result.httpStatusCode?.let { " ($it)" } ?: ""}. Please check the server logs.",
                connectionStatus = ConnectionStatus.CONNECTED
            )
            AiErrorKind.PROVIDER_RATE_LIMIT -> ClassifiedAiError(
                statusMessage = "Provider Rate Limit",
                errorMessage = cleanMessage + fallbackSummary,
                spokenMessage = "AI provider rate limits are currently active. Please wait a moment and try again.",
                connectionStatus = ConnectionStatus.CONNECTED
            )
            AiErrorKind.PROVIDER_AUTH_ERROR -> ClassifiedAiError(
                statusMessage = "Provider Authentication Error",
                errorMessage = cleanMessage + fallbackSummary,
                spokenMessage = "AI provider authentication failed. Please verify your configured API credentials.",
                connectionStatus = ConnectionStatus.CONNECTED
            )
            AiErrorKind.ALL_PROVIDERS_EXHAUSTED -> ClassifiedAiError(
                statusMessage = "All Providers Unavailable",
                errorMessage = cleanMessage + fallbackSummary,
                spokenMessage = "I apologize, but all zero-cost AI providers are currently unavailable or in rate-limit cooldown. Please try again shortly.",
                connectionStatus = ConnectionStatus.CONNECTED
            )
            AiErrorKind.UNEXPECTED_RESPONSE -> ClassifiedAiError(
                statusMessage = "Unexpected Response Error",
                errorMessage = cleanMessage,
                spokenMessage = "I received an unexpected response from the EVE backend. Please try again.",
                connectionStatus = ConnectionStatus.CONNECTED
            )
        }
    }

    private fun inferErrorKind(result: AssistantResult.Error, cleanMessage: String): AiErrorKind {
        if (result.fallbackHistory.isEmpty()) {
            return when {
                result.httpStatusCode == 401 || result.httpStatusCode == 403 -> AiErrorKind.PROVIDER_AUTH_ERROR
                result.httpStatusCode == 429 -> AiErrorKind.PROVIDER_RATE_LIMIT
                result.httpStatusCode != null -> AiErrorKind.HTTP_ERROR
                cleanMessage.contains("unexpected response", ignoreCase = true) ||
                    cleanMessage.contains("non-JSON", ignoreCase = true) ||
                    cleanMessage.contains("incomplete response", ignoreCase = true) ||
                    cleanMessage.contains("empty response", ignoreCase = true) -> AiErrorKind.UNEXPECTED_RESPONSE
                cleanMessage.startsWith("HTTP error", ignoreCase = true) -> AiErrorKind.HTTP_ERROR
                else -> AiErrorKind.BACKEND_CONNECTION_ERROR
            }
        }

        val categories = result.fallbackHistory.map { it.category.uppercase() }
        return when {
            categories.all { it == "AUTH_ERROR" } -> AiErrorKind.PROVIDER_AUTH_ERROR
            categories.all { it == "RATE_LIMIT" } -> AiErrorKind.PROVIDER_RATE_LIMIT
            result.fallbackHistory.size >= 2 -> AiErrorKind.ALL_PROVIDERS_EXHAUSTED
            else -> AiErrorKind.HTTP_ERROR
        }
    }

    private fun sanitizeSocketDetails(message: String): String {
        val cleaned = message
            .replace(Regex("""on\s+com\.android\.okhttp\.[^\s]+""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""com\.android\.okhttp\.[A-Za-z0-9_.$@]+""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""Address@[0-9a-fA-F]+""", RegexOption.IGNORE_CASE), "")
            .trim()
        return cleaned.ifBlank { "Backend connection error occurred." }
    }

    private fun formatCurrentTime(): String {
        return SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
    }
}

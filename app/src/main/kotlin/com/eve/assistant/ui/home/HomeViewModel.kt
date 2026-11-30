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
import com.eve.assistant.data.local.ConversationMemoryStore
import com.eve.assistant.data.local.InMemoryConversationMemoryStore
import com.eve.assistant.data.local.SharedPreferencesConversationMemoryStore
import com.eve.assistant.data.local.SharedPreferencesSemanticMemoryStore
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
    private var memoryStore: ConversationMemoryStore = InMemoryConversationMemoryStore()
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

    private var appContext: Context? = null
    private var voiceSessionManager: VoiceSessionManager? = null
    private var semanticMemoryStore: SharedPreferencesSemanticMemoryStore? = null

    init {
        speechManager?.let { bindSpeechManager(it) }
        ttsManager?.let { bindTtsManager(it) }
    }

    /**
     * Attaches speech and TTS managers dynamically from UI context if not injected via constructor.
     */
    fun attachContext(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        assistantRepository.attachContext(ctx)
        semanticMemoryStore = SharedPreferencesSemanticMemoryStore(ctx)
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

                if (!toolResult.requiresConfirmation) {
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

            // Read context from the store for every request so edits/deletes/clear actions
            // immediately affect what is sent to the configured provider.
            val approvedFacts = semanticMemoryStore?.relevant(query).orEmpty()
            val factContext = if (approvedFacts.isEmpty()) emptyList() else listOf(
                com.eve.assistant.data.model.ChatMessage(
                    role = "system",
                    content = "User-approved persistent facts, use only when relevant: " + approvedFacts.joinToString("; ") { it.text }
                )
            )
            when (val result = assistantRepository.interact(query, factContext + memoryStore.toPromptHistory(maxPairs = 10))) {
                is AssistantResult.Success -> {
                    val resp = result.response
                    recordExchange(query, resp.text)

                    val providerTag = if (resp.fallbackCount > 0) {
                        "Fallback: ${resp.provider.uppercase()} (${resp.model})"
                    } else {
                        "Served by ${resp.provider.uppercase()} (${resp.model})"
                    }

                    _uiState.update {
                        it.copy(
                            lastEveResponse = resp.text,
                            activeProvider = resp.provider,
                            activeModel = resp.model,
                            providerLatencyMs = resp.latencyMs,
                            fallbackCount = resp.fallbackCount,
                            statusMessage = providerTag,
                            errorMessage = null
                        )
                    }

                    // Speak the response aloud via TTS
                    ttsManager?.speak(resp.text)
                }
                is AssistantResult.Error -> {
                    val fallbackSummary = if (result.fallbackHistory.isNotEmpty()) {
                        " [" + result.fallbackHistory.joinToString(" -> ") { "${it.provider} (${it.category})" } + "]"
                    } else ""

                    _uiState.update {
                        it.copy(
                            eveState = EveState.ERROR,
                            errorMessage = result.message + fallbackSummary,
                            statusMessage = "All Providers Unavailable",
                            lastEveResponse = "I apologize, but all zero-cost AI providers are currently unavailable or in rate-limit cooldown. Please try again shortly."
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
                _uiState.update {
                    it.copy(
                        eveState = EveState.IDLE,
                        statusMessage = "Neural Engine Ready"
                    )
                }
                // Phase 4: resume wake word capture after TTS finishes
                voiceSessionManager?.onInteractionComplete()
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

        // Interrupt any ongoing TTS before listening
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

        val ctx = appContext
        if (ctx != null && WakeWordManager.state.value == WakeWordState.LISTENING) {
            // Pause WakeWordService first when user taps mic manually so AudioRecord releases cleanly
            WakeWordManager.pauseForSpeechRecognition(ctx)
            micHandoffJob?.cancel()
            micHandoffJob = viewModelScope.launch {
                delay(120)
                sm.startListening()
            }
        } else {
            sm.startListening()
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
        speechJob?.cancel()
        ttsJob?.cancel()
        aiJob?.cancel()
        micHandoffJob?.cancel()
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

    private fun formatCurrentTime(): String {
        return SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
    }
}

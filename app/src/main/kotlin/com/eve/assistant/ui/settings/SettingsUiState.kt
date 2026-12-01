package com.eve.assistant.ui.settings

import com.eve.assistant.wakeword.WakeWordState
import com.eve.assistant.data.local.AssistantLanguage
import com.eve.assistant.data.local.ResponseStyle
import com.eve.assistant.data.local.SemanticMemory

/**
 * Available synthetic voice personalities for EVE.
 */
enum class VoicePersonality(
    val displayName: String,
    val description: String
) {
    NOVA("Nova", "Warm, natural, expressive tone"),
    ECHO("Echo", "Resonant, authoritative, deep timbre"),
    SOL("Sol", "Crisp, precise, energetic delivery"),
    AURA("Aura", "Calm, ambient, soothing frequency")
}

/**
 * UI State container for Assistant Settings, Voice Tuning, and Privacy.
 */
data class SettingsUiState(
    // Assistant Settings
    val isWakeWordEnabled: Boolean = false,
    val isHapticFeedbackEnabled: Boolean = true,
    val isFloatingOverlayEnabled: Boolean = false,
    val isContinuousListeningEnabled: Boolean = false,

    // Phase 4: Wake Word Always-On state
    val wakeWordState: WakeWordState = WakeWordState.IDLE,
    val wakeWordError: String? = null,

    // Voice Settings
    val selectedVoice: VoicePersonality = VoicePersonality.NOVA,
    val speechRate: Float = 1.0f,
    val pitchMultiplier: Float = 1.0f,
    val isNoiseSuppressionEnabled: Boolean = true,
    val isSpeakingTest: Boolean = false,
    val language: AssistantLanguage = AssistantLanguage.AUTO,
    val responseStyle: ResponseStyle = ResponseStyle.CONCISE,

    // Privacy & Permissions
    val isMicPermissionGranted: Boolean = true,
    val isNotificationPermissionGranted: Boolean = true,
    val isContactsPermissionGranted: Boolean = false,
    val isCallPermissionGranted: Boolean = false,
    val isCallLogPermissionGranted: Boolean = false,
    val privacyStatusMessage: String? = null,
    // System Telemetry
    val appVersion: String = "1.0.0",
    val engineStatus: String = "Neural Voice Pipeline Ready",
    val architecture: String = "Clean Architecture + MVVM",
    val backendUrl: String = "http://127.0.0.1:3000",
    val backendKey: String = "",
    val backendStatus: String = "Not checked",
    val memories: List<SemanticMemory> = emptyList(),
    val memoryDraft: String = "",
    val editingMemoryId: String? = null,
    val allowCloudMemorySharing: Boolean = false
)

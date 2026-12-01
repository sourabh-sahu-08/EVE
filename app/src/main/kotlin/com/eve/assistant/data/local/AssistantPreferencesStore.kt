package com.eve.assistant.data.local

import android.content.Context
import androidx.core.content.edit
import com.eve.assistant.ui.settings.VoicePersonality
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class AssistantLanguage(val displayName: String, val tag: String?) {
    AUTO("Auto (En / Hi)", null),
    ENGLISH("English (India / US)", "en-IN"),
    HINDI("Hindi (हिन्दी)", "hi-IN")
}

enum class ResponseStyle(val displayName: String, val apiValue: String, val description: String) {
    CONCISE("Concise", "concise", "Short 1–2 sentence spoken replies"),
    BALANCED("Balanced", "balanced", "Natural 2–4 sentence conversational replies"),
    DETAILED("Detailed", "detailed", "Thorough explanations when needed")
}

data class AssistantPreferences(
    val selectedVoice: VoicePersonality = VoicePersonality.NOVA,
    val speechRate: Float = 1.0f,
    val pitchMultiplier: Float = 1.0f,
    val isNoiseSuppressionEnabled: Boolean = true,
    val isHapticFeedbackEnabled: Boolean = true,
    val isContinuousListeningEnabled: Boolean = false,
    val isFloatingOverlayEnabled: Boolean = false,
    val language: AssistantLanguage = AssistantLanguage.AUTO,
    val responseStyle: ResponseStyle = ResponseStyle.CONCISE,
    val allowCloudMemorySharing: Boolean = false
)

interface AssistantPreferencesStore {
    val preferences: StateFlow<AssistantPreferences>
    fun update(transform: (AssistantPreferences) -> AssistantPreferences)
    fun reset()
}

class InMemoryAssistantPreferencesStore(
    initial: AssistantPreferences = AssistantPreferences()
) : AssistantPreferencesStore {
    private val _preferences = MutableStateFlow(initial)
    override val preferences: StateFlow<AssistantPreferences> = _preferences.asStateFlow()

    override fun update(transform: (AssistantPreferences) -> AssistantPreferences) {
        _preferences.update(transform)
    }

    override fun reset() {
        _preferences.value = AssistantPreferences()
    }
}

class SharedPreferencesAssistantPreferencesStore(context: Context) : AssistantPreferencesStore {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _preferences = MutableStateFlow(readFromDisk())
    override val preferences: StateFlow<AssistantPreferences> = _preferences.asStateFlow()

    private fun readFromDisk(): AssistantPreferences {
        val voice = prefs.getString(KEY_VOICE, null)
            ?.let { name -> VoicePersonality.entries.firstOrNull { it.name == name } }
            ?: VoicePersonality.NOVA
        val lang = prefs.getString(KEY_LANGUAGE, null)
            ?.let { name -> AssistantLanguage.entries.firstOrNull { it.name == name } }
            ?: AssistantLanguage.AUTO
        val style = prefs.getString(KEY_STYLE, null)
            ?.let { name -> ResponseStyle.entries.firstOrNull { it.name == name } }
            ?: ResponseStyle.CONCISE

        return AssistantPreferences(
            selectedVoice = voice,
            speechRate = prefs.getFloat(KEY_RATE, 1.0f).coerceIn(0.5f, 2.0f),
            pitchMultiplier = prefs.getFloat(KEY_PITCH, 1.0f).coerceIn(0.75f, 1.5f),
            isNoiseSuppressionEnabled = prefs.getBoolean(KEY_NOISE_SUPPRESSION, true),
            isHapticFeedbackEnabled = prefs.getBoolean(KEY_HAPTIC, true),
            isContinuousListeningEnabled = prefs.getBoolean(KEY_CONTINUOUS, false),
            isFloatingOverlayEnabled = prefs.getBoolean(KEY_OVERLAY, false),
            language = lang,
            responseStyle = style,
            allowCloudMemorySharing = prefs.getBoolean(KEY_ALLOW_CLOUD_MEMORY_SHARING, false)
        )
    }

    override fun update(transform: (AssistantPreferences) -> AssistantPreferences) {
        val updated = transform(_preferences.value)
        _preferences.value = updated
        prefs.edit {
            putString(KEY_VOICE, updated.selectedVoice.name)
            putFloat(KEY_RATE, updated.speechRate.coerceIn(0.5f, 2.0f))
            putFloat(KEY_PITCH, updated.pitchMultiplier.coerceIn(0.75f, 1.5f))
            putBoolean(KEY_NOISE_SUPPRESSION, updated.isNoiseSuppressionEnabled)
            putBoolean(KEY_HAPTIC, updated.isHapticFeedbackEnabled)
            putBoolean(KEY_CONTINUOUS, updated.isContinuousListeningEnabled)
            putBoolean(KEY_OVERLAY, updated.isFloatingOverlayEnabled)
            putString(KEY_LANGUAGE, updated.language.name)
            putString(KEY_STYLE, updated.responseStyle.name)
            putBoolean(KEY_ALLOW_CLOUD_MEMORY_SHARING, updated.allowCloudMemorySharing)
        }
    }

    override fun reset() {
        prefs.edit { clear() }
        _preferences.value = AssistantPreferences()
    }

    companion object {
        private const val PREFS_NAME = "eve_assistant_prefs"
        private const val KEY_VOICE = "selected_voice"
        private const val KEY_RATE = "speech_rate"
        private const val KEY_PITCH = "pitch_multiplier"
        private const val KEY_NOISE_SUPPRESSION = "noise_suppression"
        private const val KEY_HAPTIC = "haptic_feedback"
        private const val KEY_CONTINUOUS = "continuous_listening"
        private const val KEY_OVERLAY = "floating_overlay"
        private const val KEY_LANGUAGE = "assistant_language"
        private const val KEY_STYLE = "response_style"
        private const val KEY_ALLOW_CLOUD_MEMORY_SHARING = "allow_cloud_memory_sharing"
    }
}

/**
 * Process-scoped shared repository so SettingsViewModel and HomeViewModel stay in real-time sync.
 */
object AssistantPreferencesManager {
    @Volatile
    private var instance: AssistantPreferencesStore? = null

    fun get(context: Context): AssistantPreferencesStore {
        return instance ?: synchronized(this) {
            instance ?: SharedPreferencesAssistantPreferencesStore(context).also { instance = it }
        }
    }
}

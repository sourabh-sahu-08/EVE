package com.eve.assistant.ui.notifications

import android.app.Application
import android.content.Intent
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.eve.assistant.audio.TextToSpeechEngine
import com.eve.assistant.audio.TextToSpeechManager
import com.eve.assistant.data.local.AssistantPreferencesManager
import com.eve.assistant.notifications.EveNotificationListenerService
import com.eve.assistant.notifications.NotificationAssistantStore
import com.eve.assistant.notifications.NotificationFilterPreferences
import com.eve.assistant.notifications.NotificationItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.update

data class NotificationsUiState(
    val hasSystemAccess: Boolean = false,
    val isServiceConnected: Boolean = false,
    val filterPrefs: NotificationFilterPreferences = NotificationFilterPreferences(),
    val notifications: List<NotificationItem> = emptyList(),
    val summaryText: String? = null,
    val statusMessage: String? = null
)

class NotificationsViewModel @JvmOverloads constructor(
    application: Application,
    private var ttsManager: TextToSpeechEngine? = null
) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val _uiState = MutableStateFlow(NotificationsUiState())
    val uiState: StateFlow<NotificationsUiState> = _uiState.asStateFlow()

    init {
        NotificationAssistantStore.init(appContext)
        refreshAccessStatus()

        combine(
            NotificationAssistantStore.isServiceConnected,
            NotificationAssistantStore.preferences,
            NotificationAssistantStore.notifications
        ) { connected, prefs, list ->
            Triple(connected, prefs, list)
        }.let { flow ->
            flow.combine(MutableStateFlow(Unit)) { triple, _ -> triple }
        }

        NotificationAssistantStore.notifications
            .combine(NotificationAssistantStore.preferences) { list, prefs -> list to prefs }
            .combine(NotificationAssistantStore.isServiceConnected) { (list, prefs), connected ->
                _uiState.update {
                    it.copy(
                        isServiceConnected = connected,
                        filterPrefs = prefs,
                        notifications = list
                    )
                }
            }
            .launchIn(viewModelScope)
    }

    fun refreshAccessStatus() {
        val granted = runCatching {
            EveNotificationListenerService.isNotificationAccessGranted(appContext)
        }.getOrDefault(false)
        _uiState.update { it.copy(hasSystemAccess = granted) }
    }

    fun setAssistantEnabled(enabled: Boolean) {
        NotificationAssistantStore.setEnabledByUser(enabled, appContext)
        _uiState.update {
            it.copy(
                summaryText = null,
                statusMessage = if (enabled) "Notification assistant enabled locally." else "Notification assistant disabled and active cache cleared."
            )
        }
    }

    fun toggleIgnorePackage(packageName: String) {
        NotificationAssistantStore.toggleIgnoredPackage(packageName, appContext)
    }

    fun toggleIgnoreCategory(category: String) {
        NotificationAssistantStore.toggleIgnoredCategory(category, appContext)
    }

    fun openSystemNotificationAccessSettings() {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { appContext.startActivity(intent) }
    }

    fun readNotificationAloud(item: NotificationItem) {
        val tts = ensureTts()
        val spoken = if (item.title.isNotBlank() && item.text.isNotBlank()) {
            "Notification from ${item.appLabel}. ${item.title}: ${item.text}"
        } else {
            "Notification from ${item.appLabel}. ${item.title.ifBlank { item.text }}"
        }
        tts.speak(spoken)
        _uiState.update { it.copy(statusMessage = "Reading notification from ${item.appLabel} locally via TTS.") }
    }

    fun summarizeSelectedOrAll(appFilter: String? = null) {
        val summary = NotificationAssistantStore.summarizeLocally(
            items = _uiState.value.notifications,
            appFilter = appFilter
        )
        ensureTts().speak(summary)
        _uiState.update { it.copy(summaryText = summary, statusMessage = "Generated local summary on-device (0 cloud uploads).") }
    }

    fun clearActiveCache() {
        NotificationAssistantStore.clearAllNotifications()
        _uiState.update { it.copy(summaryText = null, statusMessage = "Cleared in-memory notification list.") }
    }

    private fun ensureTts(): TextToSpeechEngine {
        ttsManager?.let { return it }
        val prefs = AssistantPreferencesManager.get(appContext).preferences.value
        return TextToSpeechManager(appContext).apply {
            setVoicePersonality(prefs.selectedVoice)
            setSpeechRate(prefs.speechRate)
            setPitch(prefs.pitchMultiplier)
            setLanguage(prefs.language.tag)
            ttsManager = this
        }
    }

    override fun onCleared() {
        ttsManager?.shutdown()
        ttsManager = null
        super.onCleared()
    }
}

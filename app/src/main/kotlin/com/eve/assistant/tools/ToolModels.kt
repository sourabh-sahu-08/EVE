package com.eve.assistant.tools

/**
 * Target settings panel supported by [DeviceActionTool].
 */
enum class SettingsTarget {
    MAIN,
    WIFI,
    WIFI_PANEL,
    BLUETOOTH,
    BATTERY,
    DISPLAY,
    BRIGHTNESS,
    SOUND,
    VIBRATION,
    DND,
    LOCATION,
    NOTIFICATION_LISTENER,
    APP_DETAILS
}

/**
 * Classified user intent produced by [IntentClassifier].
 */
sealed interface ToolIntent {
    data object GetTimeDate : ToolIntent
    data object GetBatteryStatus : ToolIntent
    data object GetConnectivityStatus : ToolIntent
    data object GetStorageInfo : ToolIntent
    data object GetDeviceInfo : ToolIntent

    data class SetFlashlight(val enabled: Boolean) : ToolIntent
    data class SetVolumePercent(val stream: VolumeStream, val percent: Int) : ToolIntent
    data class ReadVolume(val stream: VolumeStream) : ToolIntent

    data class PrepareSms(val contactQuery: String, val messageBody: String = "") : ToolIntent
    data class ReadNotifications(val appFilter: String? = null, val summarize: Boolean = false) : ToolIntent

    data class OpenApp(val appName: String) : ToolIntent
    data class SetAlarm(val hour24: Int, val minute: Int, val label: String = "EVE Alarm") : ToolIntent
    data class ScheduleReminder(val text: String, val atMillis: Long) : ToolIntent
    data object CancelNextReminder : ToolIntent
    data class RescheduleNextReminder(val atMillis: Long) : ToolIntent
    data class OpenWebsite(val url: String, val displayName: String) : ToolIntent
    data class OpenSettings(val target: SettingsTarget) : ToolIntent
    data class ShareText(val content: String) : ToolIntent

    data class SaveNote(val content: String) : ToolIntent
    data class SaveMemory(val content: String) : ToolIntent
    data class SearchMemory(val query: String) : ToolIntent
    data class UpdateMemory(val targetQuery: String, val newContent: String) : ToolIntent
    data class DeleteMemory(val targetQuery: String) : ToolIntent
    data object ListMemories : ToolIntent
    data object DoNotRememberConversation : ToolIntent
    data object ListNotes : ToolIntent
    data object ClearNotes : ToolIntent

    data class CallContact(val contactName: String) : ToolIntent
    data class CallNumber(val phoneNumber: String) : ToolIntent
    data object RedialLastCall : ToolIntent
    data class SearchContact(val query: String) : ToolIntent
    data object AnswerIncomingCall : ToolIntent
    data object RejectIncomingCall : ToolIntent
    data object EndActiveCall : ToolIntent
    data class MuteActiveCall(val muted: Boolean) : ToolIntent
    data class ToggleSpeaker(val speakerOn: Boolean) : ToolIntent
    data object QueryCallsYesterday : ToolIntent
    data class QueryMissedCalls(val countOnly: Boolean = false) : ToolIntent
    data object QueryLastCaller : ToolIntent
    data class QueryContactLastCall(val contactName: String) : ToolIntent
    data object QueryRecentOutgoingCalls : ToolIntent

    data object ConfirmPendingAction : ToolIntent
    data object CancelPendingAction : ToolIntent
    data object GeneralChat : ToolIntent
}

/**
 * Rich intent classification outcome supporting confidence scoring and ambiguity clarification.
 */
data class IntentClassificationResult(
    val intent: ToolIntent,
    val confidence: Float,
    val alternatives: List<ToolIntent> = emptyList(),
    val clarificationQuestion: String? = null
)

/**
 * Descriptive metadata for a registered assistant capability.
 */
data class ToolMetadata(
    val id: String,
    val displayName: String,
    val description: String,
    val requiresConfirmation: Boolean,
    val requiredPermissions: List<String> = emptyList()
)

/**
 * Result returned by [ToolExecutor] when an on-device tool handles (or proposes) an action.
 */
data class ToolResult(
    val handled: Boolean,
    val toolId: String,
    val spokenResponse: String,
    val requiresConfirmation: Boolean = false
)

/**
 * Holds a deferred external action awaiting explicit verbal/UI user confirmation.
 */
data class PendingToolAction(
    val toolId: String,
    val confirmationPrompt: String,
    val execute: () -> ToolResult
)

/**
 * Validated preparation result for a single step inside [com.eve.assistant.tasks.TaskOrchestrator].
 */
sealed interface StepPreparation {
    data class Immediate(val result: ToolResult) : StepPreparation
    data class NeedsConfirmation(val pendingAction: PendingToolAction) : StepPreparation
    data class Rejected(val reason: String) : StepPreparation
}

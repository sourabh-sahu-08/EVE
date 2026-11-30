package com.eve.assistant.tools

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

/**
 * Orchestrates intent classification, confirmation gating, and local tool execution.
 * Returns null from [tryHandle] when a query belongs to the general AI conversation pipeline.
 */
class ToolExecutor(
    private val classifier: IntentClassifier = IntentClassifier(),
    private val deviceInfoTool: DeviceInfoTool? = null,
    private val deviceActionTool: DeviceActionTool? = null,
    private val productivityTool: ProductivityTool? = null,
    private val reminderTool: ReminderTool? = null,
    private val callTool: CallTool? = null,
    private val permissionGranted: (String) -> Boolean = { true }
) {

    private var pendingAction: PendingToolAction? = null

    fun hasPendingConfirmation(): Boolean = pendingAction != null

    fun tryHandle(query: String): ToolResult? {
        val intent = classifier.classify(query, hasPendingConfirmation = pendingAction != null)

        when (intent) {
            is ToolIntent.ConfirmPendingAction -> {
                val action = pendingAction
                pendingAction = null
                return action?.execute?.invoke()
            }
            is ToolIntent.CancelPendingAction -> {
                pendingAction = null
                return ToolResult(
                    handled = true,
                    toolId = "action_cancelled",
                    spokenResponse = "Okay, I cancelled that action."
                )
            }
            is ToolIntent.GeneralChat -> {
                // New conversational topic clears any unconfirmed pending prompt
                pendingAction = null
                return null
            }
            else -> {
                // Any fresh explicit command replaces old pending confirmation
                pendingAction = null
            }
        }

        val capabilityId = capabilityId(intent) ?: return null
        val capability = ToolRegistry.capabilities.firstOrNull { it.id == capabilityId } ?: return null
        if (capability.requiredPermissions.any { !permissionGranted(it) }) {
            return ToolResult(
                handled = true,
                toolId = "permission_required",
                spokenResponse = if (capability.id in setOf("schedule_reminder", "reschedule_reminder")) {
                    "Notification permission is needed. Enable reminder notifications in EVE Settings, then try again."
                } else "EVE cannot perform this action because a required Android permission is unavailable."
            )
        }

        return when (intent) {
            is ToolIntent.GetTimeDate -> deviceInfoTool?.getTimeAndDate()
            is ToolIntent.GetBatteryStatus -> deviceInfoTool?.getBatteryStatus()
            is ToolIntent.GetConnectivityStatus -> deviceInfoTool?.getConnectivityStatus()
            is ToolIntent.GetDeviceInfo -> deviceInfoTool?.getDeviceInfo()

            is ToolIntent.SaveNote -> productivityTool?.saveNote(intent.content)
            is ToolIntent.ScheduleReminder -> reminderTool?.schedule(intent.text, intent.atMillis)
            ToolIntent.CancelNextReminder -> reminderTool?.cancelNext()
            is ToolIntent.RescheduleNextReminder -> reminderTool?.rescheduleNext(intent.atMillis)
            is ToolIntent.ListNotes -> productivityTool?.listNotes()
            is ToolIntent.ClearNotes -> queueForConfirmation(
                PendingToolAction(
                    toolId = "clear_notes",
                    confirmationPrompt = "This will permanently clear all local notes. Should I continue?",
                    execute = {
                        productivityTool?.clearNotes() ?: ToolResult(
                            handled = false,
                            toolId = "clear_notes",
                            spokenResponse = "Notes storage is unavailable."
                        )
                    }
                )
            )

            is ToolIntent.OpenApp -> queueForConfirmation(deviceActionTool?.prepareOpenApp(intent.appName))
            is ToolIntent.SetAlarm -> queueForConfirmation(
                deviceActionTool?.prepareSetAlarm(intent.hour24, intent.minute, intent.label)
            )
            is ToolIntent.OpenWebsite -> queueForConfirmation(
                deviceActionTool?.prepareOpenWebsite(intent.url, intent.displayName)
            )
            is ToolIntent.OpenSettings -> queueForConfirmation(deviceActionTool?.prepareOpenSettings(intent.target))
            is ToolIntent.ShareText -> queueForConfirmation(deviceActionTool?.prepareShareText(intent.content))

            is ToolIntent.CallContact -> queueForConfirmation(callTool?.prepareCallContact(intent.contactName))
            is ToolIntent.CallNumber -> queueForConfirmation(callTool?.prepareCallNumber(intent.phoneNumber))
            ToolIntent.RedialLastCall -> queueForConfirmation(callTool?.prepareRedial())
            is ToolIntent.SearchContact -> callTool?.searchContact(intent.query)
            ToolIntent.AnswerIncomingCall -> callTool?.answerCall()
            ToolIntent.RejectIncomingCall -> callTool?.rejectCall()
            ToolIntent.EndActiveCall -> callTool?.endCall()
            is ToolIntent.MuteActiveCall -> callTool?.setMuted(intent.muted)
            is ToolIntent.ToggleSpeaker -> callTool?.setSpeaker(intent.speakerOn)

            ToolIntent.ConfirmPendingAction,
            ToolIntent.CancelPendingAction,
            ToolIntent.GeneralChat -> null
        }
    }

    private fun queueForConfirmation(action: PendingToolAction?): ToolResult? {
        if (action == null) return null
        val capability = ToolRegistry.capabilities.firstOrNull { it.id == action.toolId } ?: return null
        if (!capability.requiresConfirmation) return action.execute()
        pendingAction = action
        return ToolResult(
            handled = true,
            toolId = action.toolId,
            spokenResponse = action.confirmationPrompt,
            requiresConfirmation = true
        )
    }

    fun clearPending() {
        pendingAction = null
    }

    private fun capabilityId(intent: ToolIntent): String? = when (intent) {
        ToolIntent.GetTimeDate -> "device_time_date"
        ToolIntent.GetBatteryStatus -> "device_battery"
        ToolIntent.GetConnectivityStatus -> "device_connectivity"
        ToolIntent.GetDeviceInfo -> "device_info"
        is ToolIntent.OpenApp -> "open_app"
        is ToolIntent.SetAlarm -> "set_alarm"
        is ToolIntent.OpenWebsite -> "open_website"
        is ToolIntent.OpenSettings -> "open_settings"
        is ToolIntent.ShareText -> "share_text"
        is ToolIntent.ScheduleReminder -> "schedule_reminder"
        ToolIntent.CancelNextReminder -> "cancel_reminder"
        is ToolIntent.RescheduleNextReminder -> "reschedule_reminder"
        is ToolIntent.SaveNote, ToolIntent.ListNotes -> "notes_reminders"
        ToolIntent.ClearNotes -> "clear_notes"
        is ToolIntent.CallContact -> "call_contact"
        is ToolIntent.CallNumber -> "call_number"
        ToolIntent.RedialLastCall -> "redial_call"
        is ToolIntent.SearchContact -> "search_contact"
        ToolIntent.AnswerIncomingCall,
        ToolIntent.RejectIncomingCall,
        ToolIntent.EndActiveCall,
        is ToolIntent.MuteActiveCall,
        is ToolIntent.ToggleSpeaker -> "in_call_control"
        ToolIntent.ConfirmPendingAction,
        ToolIntent.CancelPendingAction,
        ToolIntent.GeneralChat -> null
    }

    companion object {
        fun createAndroidDefault(context: Context): ToolExecutor {
            val appCtx = context.applicationContext
            val contactRepo = com.eve.assistant.calling.repository.AndroidContactRepository(appCtx)
            val callMgr = com.eve.assistant.calling.AndroidCallManager(appCtx)
            val callLogRepo = com.eve.assistant.calling.repository.AndroidCallLogRepository(appCtx, contactRepo)

            return ToolExecutor(
                classifier = IntentClassifier(),
                deviceInfoTool = DeviceInfoTool(AndroidDeviceInfoProvider(appCtx)),
                deviceActionTool = DeviceActionTool(AndroidDeviceActionPerformer(appCtx)),
                productivityTool = ProductivityTool(SharedPreferencesNotesStore(appCtx)),
                reminderTool = ReminderTool(AndroidReminderScheduler(appCtx)),
                callTool = CallTool(callMgr, contactRepo, callLogRepo),
                permissionGranted = { permission ->
                    ContextCompat.checkSelfPermission(appCtx, permission) == PackageManager.PERMISSION_GRANTED
                }
            )
        }
    }
}

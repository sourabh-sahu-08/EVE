package com.eve.assistant.tools

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.eve.assistant.data.local.SemanticMemoryStore
import com.eve.assistant.data.local.SensitiveMemoryGuard
import com.eve.assistant.data.local.SharedPreferencesSemanticMemoryStore
import com.eve.assistant.data.model.StructuredAction

/**
 * Orchestrates intent classification, follow-up context resolution, confirmation gating,
 * allowlisted AI structured-action bridging, and local tool execution.
 * Returns null from [tryHandle] when a query belongs to the general AI conversation pipeline.
 */
class ToolExecutor(
    private val classifier: IntentClassifier = IntentClassifier(),
    private val deviceInfoTool: DeviceInfoTool? = null,
    private val deviceActionTool: DeviceActionTool? = null,
    private val productivityTool: ProductivityTool? = null,
    private val reminderTool: ReminderTool? = null,
    private val callTool: CallTool? = null,
    private val smsTool: SmsTool? = null,
    private val notificationTool: NotificationTool? = null,
    private val semanticMemoryStore: SemanticMemoryStore? = null,
    private val memoryTool: MemoryTool? = semanticMemoryStore?.let { MemoryTool(it) },
    private val contextTracker: ConversationContextTracker = ConversationContextTracker(),
    private val permissionGranted: (String) -> Boolean = { true }
) {

    private var pendingAction: PendingToolAction? = null

    fun hasPendingConfirmation(): Boolean = pendingAction != null

    fun resetContext() {
        pendingAction = null
        contextTracker.clear()
    }

    fun tryHandle(query: String): ToolResult? {
        val resolvedQuery = if (pendingAction == null) {
            contextTracker.resolveFollowUp(query)
        } else {
            query
        }

        val intent = classifier.classify(resolvedQuery, hasPendingConfirmation = pendingAction != null)

        when (intent) {
            is ToolIntent.ConfirmPendingAction -> {
                val action = pendingAction
                pendingAction = null
                return action?.execute?.invoke()
            }
            is ToolIntent.CancelPendingAction -> {
                pendingAction = null
                callTool?.clearPendingResolution()
                smsTool?.clearPendingResolution()
                return ToolResult(
                    handled = true,
                    toolId = "action_cancelled",
                    spokenResponse = "Okay, I cancelled that action."
                )
            }
            else -> Unit
        }

        // Multi-turn contact / number disambiguation state machine runs before general intent routing
        if (callTool?.hasPendingResolution() == true && intent is ToolIntent.GeneralChat) {
            when (val outcome = callTool.tryResolvePending(resolvedQuery)) {
                is PendingResolutionOutcome.ReadyForConfirmation -> {
                    pendingAction = outcome.pendingAction
                    return ToolResult(
                        handled = true,
                        toolId = outcome.pendingAction.toolId,
                        spokenResponse = outcome.pendingAction.confirmationPrompt,
                        requiresConfirmation = true
                    )
                }
                is PendingResolutionOutcome.PromptNextStep -> return outcome.result
                is PendingResolutionOutcome.Terminal -> return outcome.result
                PendingResolutionOutcome.NotRelevant -> Unit
            }
        }

        if (smsTool?.hasPendingResolution() == true && intent is ToolIntent.GeneralChat) {
            when (val outcome = smsTool.tryResolvePending(resolvedQuery)) {
                is PendingResolutionOutcome.ReadyForConfirmation -> {
                    pendingAction = outcome.pendingAction
                    return ToolResult(
                        handled = true,
                        toolId = outcome.pendingAction.toolId,
                        spokenResponse = outcome.pendingAction.confirmationPrompt,
                        requiresConfirmation = true
                    )
                }
                is PendingResolutionOutcome.PromptNextStep -> return outcome.result
                is PendingResolutionOutcome.Terminal -> return outcome.result
                PendingResolutionOutcome.NotRelevant -> Unit
            }
        }

        when (intent) {
            is ToolIntent.GeneralChat -> {
                // Capture implicit "Who is Rahul?" style entity hints for follow-up calls
                contextTracker.observeContactSearchQuery(resolvedQuery)
                pendingAction = null
                return null
            }
            else -> {
                // Any fresh explicit command replaces old pending confirmation/resolution
                pendingAction = null
                callTool?.clearPendingResolution()
                smsTool?.clearPendingResolution()
            }
        }

        val result = executeIntent(intent)
        contextTracker.observeQuery(intent, result)
        return result
    }

    /**
     * Converts a backend-validated [StructuredAction] into a typed [ToolIntent] and routes it
     * strictly through [ToolRegistry] permission and confirmation gates. Never bypasses allowlists.
     */
    fun handleStructuredAction(action: StructuredAction): ToolResult? {
        val type = action.type.lowercase()
        if (ToolRegistry.capabilities.none { it.id == type } &&
            type !in setOf("device_info", "save_note", "list_notes", "save_memory", "device_storage")
        ) {
            return null
        }

        val intent: ToolIntent? = when (type) {
            "call_contact" -> action.params["contactName"]?.takeIf { it.isNotBlank() }?.let { ToolIntent.CallContact(it) }
            "call_number" -> action.params["phoneNumber"]?.takeIf { it.isNotBlank() }?.let { ToolIntent.CallNumber(it) }
            "search_contact" -> action.params["contactName"]?.takeIf { it.isNotBlank() }?.let { ToolIntent.SearchContact(it) }
            "redial_call" -> ToolIntent.RedialLastCall
            "open_app" -> action.params["appName"]?.takeIf { it.isNotBlank() }?.let { ToolIntent.OpenApp(it) }
            "open_settings" -> {
                val target = runCatching {
                    SettingsTarget.valueOf((action.params["target"] ?: "MAIN").uppercase())
                }.getOrDefault(SettingsTarget.MAIN)
                ToolIntent.OpenSettings(target)
            }
            "open_website" -> action.params["url"]?.takeIf { it.startsWith("http") }?.let { url ->
                ToolIntent.OpenWebsite(url = url, displayName = url.removePrefix("https://").removePrefix("http://"))
            }
            "set_alarm" -> {
                val h = action.params["hour24"]?.toIntOrNull()
                val m = action.params["minute"]?.toIntOrNull()
                val label = action.params["label"]?.takeIf { it.isNotBlank() } ?: "EVE Alarm"
                if (h != null && h in 0..23 && m != null && m in 0..59) ToolIntent.SetAlarm(h, m, label) else null
            }
            "schedule_reminder" -> {
                val text = action.params["text"]?.takeIf { it.isNotBlank() }
                val delayMin = action.params["delayMinutes"]?.toLongOrNull()
                if (text != null && delayMin != null && delayMin in 1..10080) {
                    ToolIntent.ScheduleReminder(text, System.currentTimeMillis() + delayMin * 60_000L)
                } else null
            }
            "save_note" -> action.params["content"]?.takeIf { it.isNotBlank() }?.let { ToolIntent.SaveNote(it) }
            "save_memory" -> action.params["content"]?.takeIf { it.isNotBlank() }?.let { ToolIntent.SaveMemory(it) }
            "search_memory" -> action.params["query"]?.takeIf { it.isNotBlank() }?.let { ToolIntent.SearchMemory(it) }
            "update_memory" -> {
                val target = action.params["targetQuery"]?.takeIf { it.isNotBlank() }
                val newContent = action.params["newContent"]?.takeIf { it.isNotBlank() }
                if (target != null && newContent != null) ToolIntent.UpdateMemory(target, newContent) else null
            }
            "delete_memory" -> action.params["targetQuery"]?.takeIf { it.isNotBlank() }?.let { ToolIntent.DeleteMemory(it) }
            "list_memories" -> ToolIntent.ListMemories
            "list_notes" -> ToolIntent.ListNotes
            "device_info" -> when (action.params["metric"]?.lowercase()) {
                "time" -> ToolIntent.GetTimeDate
                "battery" -> ToolIntent.GetBatteryStatus
                "connectivity" -> ToolIntent.GetConnectivityStatus
                "device" -> ToolIntent.GetDeviceInfo
                else -> null
            }
            else -> null
        }

        val safeIntent = intent ?: return null
        val result = executeIntent(safeIntent)
        contextTracker.observeQuery(safeIntent, result)
        return result
    }

    private fun executeIntent(intent: ToolIntent): ToolResult? {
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
            is ToolIntent.GetStorageInfo -> deviceInfoTool?.getStorageInfo()
            is ToolIntent.GetDeviceInfo -> deviceInfoTool?.getDeviceInfo()
            is ToolIntent.SetFlashlight -> deviceActionTool?.setFlashlight(intent.enabled)
            is ToolIntent.SetVolumePercent -> deviceActionTool?.setVolumePercent(intent.stream, intent.percent)
            is ToolIntent.ReadVolume -> deviceActionTool?.readVolume(intent.stream)
            is ToolIntent.PrepareSms -> queueForConfirmation(smsTool?.prepareSms(intent.contactQuery, intent.messageBody))
            is ToolIntent.ReadNotifications -> notificationTool?.readOrSummarize(intent.appFilter, intent.summarize)

            is ToolIntent.SaveNote -> productivityTool?.saveNote(intent.content)
            is ToolIntent.SaveMemory -> {
                if (SensitiveMemoryGuard.isSensitive(intent.content)) {
                    ToolResult(
                        handled = true,
                        toolId = "save_memory",
                        spokenResponse = "For your security, I cannot store passwords, API keys, tokens, or financial account details in personal memory."
                    )
                } else {
                    queueForConfirmation(
                        memoryTool?.prepareSaveMemory(intent.content) ?: PendingToolAction(
                            toolId = "save_memory",
                            confirmationPrompt = "Personal memory storage is unavailable.",
                            execute = { ToolResult(true, "save_memory", "Personal memory storage is unavailable.") }
                        )
                    )
                }
            }
            is ToolIntent.SearchMemory -> memoryTool?.searchMemory(intent.query)
                ?: ToolResult(true, "search_memory", "Personal memory storage is unavailable.")
            is ToolIntent.UpdateMemory -> {
                if (SensitiveMemoryGuard.isSensitive(intent.newContent)) {
                    ToolResult(
                        handled = true,
                        toolId = "update_memory",
                        spokenResponse = "For your security, I cannot store passwords, API keys, tokens, or financial account details in personal memory."
                    )
                } else {
                    queueForConfirmation(
                        memoryTool?.prepareUpdateMemory(intent.targetQuery, intent.newContent)
                    )
                }
            }
            is ToolIntent.DeleteMemory -> queueForConfirmation(
                memoryTool?.prepareDeleteMemory(intent.targetQuery)
            )
            ToolIntent.ListMemories -> memoryTool?.listMemories()
                ?: ToolResult(true, "list_memories", "Personal memory storage is unavailable.")
            ToolIntent.DoNotRememberConversation -> {
                pendingAction = null
                callTool?.clearPendingResolution()
                smsTool?.clearPendingResolution()
                ToolResult(
                    handled = true,
                    toolId = "do_not_remember",
                    spokenResponse = "Understood. I will not save anything from this conversation."
                )
            }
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
            ToolIntent.QueryCallsYesterday -> callTool?.queryCallsYesterday()
            is ToolIntent.QueryMissedCalls -> callTool?.queryMissedCalls(intent.countOnly)
            ToolIntent.QueryLastCaller -> callTool?.queryLastCaller()
            is ToolIntent.QueryContactLastCall -> callTool?.queryContactLastCall(intent.contactName)
            ToolIntent.QueryRecentOutgoingCalls -> callTool?.queryRecentOutgoingCalls()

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
        ToolIntent.GetStorageInfo -> "device_storage"
        ToolIntent.GetDeviceInfo -> "device_info"
        is ToolIntent.SetFlashlight -> "flashlight_control"
        is ToolIntent.SetVolumePercent,
        is ToolIntent.ReadVolume -> "volume_control"
        is ToolIntent.PrepareSms -> "prepare_sms"
        is ToolIntent.ReadNotifications -> "notification_assistant"
        is ToolIntent.OpenApp -> "open_app"
        is ToolIntent.SetAlarm -> "set_alarm"
        is ToolIntent.OpenWebsite -> "open_website"
        is ToolIntent.OpenSettings -> "open_settings"
        is ToolIntent.ShareText -> "share_text"
        is ToolIntent.ScheduleReminder -> "schedule_reminder"
        ToolIntent.CancelNextReminder -> "cancel_reminder"
        is ToolIntent.RescheduleNextReminder -> "reschedule_reminder"
        is ToolIntent.SaveNote, ToolIntent.ListNotes -> "notes_reminders"
        is ToolIntent.SaveMemory -> "save_memory"
        is ToolIntent.SearchMemory -> "search_memory"
        is ToolIntent.UpdateMemory -> "update_memory"
        is ToolIntent.DeleteMemory -> "delete_memory"
        ToolIntent.ListMemories -> "list_memories"
        ToolIntent.DoNotRememberConversation -> "save_memory"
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
        ToolIntent.QueryCallsYesterday,
        is ToolIntent.QueryMissedCalls,
        ToolIntent.QueryLastCaller,
        is ToolIntent.QueryContactLastCall,
        ToolIntent.QueryRecentOutgoingCalls -> "call_history"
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
                smsTool = SmsTool(AndroidSmsLauncher(appCtx), contactRepo),
                notificationTool = NotificationTool {
                    com.eve.assistant.notifications.EveNotificationListenerService.isNotificationAccessGranted(appCtx)
                },
                semanticMemoryStore = SharedPreferencesSemanticMemoryStore(appCtx),
                permissionGranted = { permission ->
                    ContextCompat.checkSelfPermission(appCtx, permission) == PackageManager.PERMISSION_GRANTED
                }
            )
        }
    }
}

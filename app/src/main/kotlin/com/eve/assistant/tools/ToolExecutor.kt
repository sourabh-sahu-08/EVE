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
        val type = action.type.trim().lowercase()
        // Reject raw control chars or dangerous metacharacters on every parameter defensively
        if (action.params.values.any { isUnsafeActionParam(it) }) {
            return null
        }

        val intent: ToolIntent? = when (type) {
            "call_contact" -> action.params["contactName"]?.trim()?.takeIf { it.isNotBlank() }?.let { ToolIntent.CallContact(it) }
            "call_number" -> action.params["phoneNumber"]?.trim()?.takeIf { it.isNotBlank() }?.let { ToolIntent.CallNumber(it) }
            "search_contact" -> action.params["contactName"]?.trim()?.takeIf { it.isNotBlank() }?.let { ToolIntent.SearchContact(it) }
            "redial_call" -> ToolIntent.RedialLastCall
            "open_app" -> action.params["appName"]?.trim()?.takeIf { it.isNotBlank() }?.let { ToolIntent.OpenApp(it) }
            "open_settings" -> {
                val target = runCatching {
                    SettingsTarget.valueOf((action.params["target"] ?: "MAIN").trim().uppercase())
                }.getOrDefault(SettingsTarget.MAIN)
                ToolIntent.OpenSettings(target)
            }
            "open_website" -> action.params["url"]?.trim()?.takeIf { it.startsWith("https://") }?.let { url ->
                ToolIntent.OpenWebsite(url = url, displayName = url.removePrefix("https://"))
            }
            "set_alarm" -> {
                val h = action.params["hour24"]?.toIntOrNull()
                val m = action.params["minute"]?.toIntOrNull()
                val label = action.params["label"]?.trim()?.takeIf { it.isNotBlank() } ?: "EVE Alarm"
                if (h != null && h in 0..23 && m != null && m in 0..59) ToolIntent.SetAlarm(h, m, label) else null
            }
            "schedule_reminder" -> {
                val text = action.params["text"]?.trim()?.takeIf { it.isNotBlank() }
                val delayMin = action.params["delayMinutes"]?.toLongOrNull()
                if (text != null && delayMin != null && delayMin in 1..10080) {
                    ToolIntent.ScheduleReminder(text, System.currentTimeMillis() + delayMin * 60_000L)
                } else null
            }
            "save_note" -> action.params["content"]?.trim()?.takeIf { it.isNotBlank() }?.let { ToolIntent.SaveNote(it) }
            // All personal-memory mutations must enter the local confirmation flow via MemoryTool;
            // cloud-initiated reads (search_memory / list_memories) are rejected to preserve isolation.
            "save_memory" -> action.params["content"]?.trim()?.takeIf { it.isNotBlank() }?.let { ToolIntent.SaveMemory(it) }
            "update_memory" -> {
                val target = action.params["targetQuery"]?.trim()?.takeIf { it.isNotBlank() }
                val newContent = action.params["newContent"]?.trim()?.takeIf { it.isNotBlank() }
                if (target != null && newContent != null) ToolIntent.UpdateMemory(target, newContent) else null
            }
            "delete_memory" -> action.params["targetQuery"]?.trim()?.takeIf { it.isNotBlank() }?.let { ToolIntent.DeleteMemory(it) }
            "list_notes" -> ToolIntent.ListNotes
            "device_info" -> when (action.params["metric"]?.trim()?.lowercase()) {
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

    /**
     * Prepares a single typed task step strictly through [ToolRegistry] allowlists,
     * Android permission checks, injection filters, and mandatory confirmation policies.
     * External `requiresConfirmation=false` flags are ignored completely.
     */
    fun prepareTaskStep(
        actionType: String,
        params: Map<String, String>,
        forceConfirmation: Boolean = false
    ): StepPreparation {
        val normalized = actionType.trim().lowercase()
        if (params.values.any { isUnsafeActionParam(it) }) {
            return StepPreparation.Rejected("Step parameters failed security validation.")
        }

        val intent = buildValidatedIntent(normalized, params)
            ?: return StepPreparation.Rejected("Action \"$normalized\" is not permitted or is missing required parameters.")

        val capabilityId = capabilityId(intent)
            ?: return StepPreparation.Rejected("Action \"$normalized\" is not registered in ToolRegistry.")
        val capability = ToolRegistry.capabilities.firstOrNull { it.id == capabilityId }
            ?: return StepPreparation.Rejected("Capability \"$capabilityId\" is not registered in ToolRegistry.")

        if (capability.requiredPermissions.any { !permissionGranted(it) }) {
            val missingMsg = if (capability.id in setOf("schedule_reminder", "reschedule_reminder")) {
                "Notification permission is required to schedule reminders."
            } else {
                "Required Android permission (${capability.requiredPermissions.joinToString()}) is not granted."
            }
            return StepPreparation.Rejected(missingMsg)
        }

        if (intent is ToolIntent.SaveMemory && SensitiveMemoryGuard.isSensitive(intent.content)) {
            return StepPreparation.Rejected("Passwords, API keys, tokens, and financial details cannot be saved to memory.")
        }
        if (intent is ToolIntent.UpdateMemory && SensitiveMemoryGuard.isSensitive(intent.newContent)) {
            return StepPreparation.Rejected("Passwords, API keys, tokens, and financial details cannot be saved to memory.")
        }

        val mustConfirm = capability.requiresConfirmation || forceConfirmation
        val pendingOrImmediate = buildPendingActionForIntent(intent)
        return if (pendingOrImmediate != null) {
            if (mustConfirm) {
                StepPreparation.NeedsConfirmation(pendingOrImmediate)
            } else {
                StepPreparation.Immediate(pendingOrImmediate.execute())
            }
        } else if (mustConfirm) {
            StepPreparation.NeedsConfirmation(
                PendingToolAction(
                    toolId = capabilityId,
                    confirmationPrompt = "Should I execute $capabilityId?",
                    execute = {
                        executeIntent(intent)
                            ?: ToolResult(false, capabilityId, "On-device tool \"$capabilityId\" is unavailable.")
                    }
                )
            )
        } else {
            val immediate = executeIntent(intent)
                ?: return StepPreparation.Rejected("On-device tool \"$capabilityId\" is unavailable in the current context.")
            if (immediate.requiresConfirmation) {
                StepPreparation.Rejected(immediate.spokenResponse)
            } else {
                StepPreparation.Immediate(immediate)
            }
        }
    }

    private fun buildValidatedIntent(type: String, params: Map<String, String>): ToolIntent? = when (type) {
        "device_time_date" -> ToolIntent.GetTimeDate
        "device_battery" -> ToolIntent.GetBatteryStatus
        "device_connectivity" -> ToolIntent.GetConnectivityStatus
        "device_storage" -> ToolIntent.GetStorageInfo
        "device_info" -> when (params["metric"]?.trim()?.lowercase()) {
            "time" -> ToolIntent.GetTimeDate
            "battery" -> ToolIntent.GetBatteryStatus
            "connectivity" -> ToolIntent.GetConnectivityStatus
            "storage" -> ToolIntent.GetStorageInfo
            else -> ToolIntent.GetDeviceInfo
        }
        "flashlight_control" -> ToolIntent.SetFlashlight(params["enabled"]?.equals("false", ignoreCase = true) != true)
        "volume_control" -> {
            val stream = runCatching {
                VolumeStream.valueOf((params["stream"] ?: "MEDIA").trim().uppercase())
            }.getOrDefault(VolumeStream.MEDIA)
            val pct = params["percent"]?.toIntOrNull()
            if (pct != null && pct in 0..100) ToolIntent.SetVolumePercent(stream, pct) else ToolIntent.ReadVolume(stream)
        }
        "call_contact" -> params["contactName"]?.trim()?.takeIf { it.isNotBlank() }?.let { ToolIntent.CallContact(it) }
        "call_number" -> params["phoneNumber"]?.trim()?.takeIf { it.isNotBlank() }?.let { ToolIntent.CallNumber(it) }
        "search_contact" -> params["contactName"]?.trim()?.takeIf { it.isNotBlank() }?.let { ToolIntent.SearchContact(it) }
        "redial_call" -> ToolIntent.RedialLastCall
        "prepare_sms" -> params["contactQuery"]?.trim()?.takeIf { it.isNotBlank() }?.let { target ->
            ToolIntent.PrepareSms(target, params["messageBody"]?.trim().orEmpty())
        }
        "open_app" -> params["appName"]?.trim()?.takeIf { it.isNotBlank() }?.let { ToolIntent.OpenApp(it) }
        "open_settings" -> {
            val target = runCatching {
                SettingsTarget.valueOf((params["target"] ?: "MAIN").trim().uppercase())
            }.getOrDefault(SettingsTarget.MAIN)
            ToolIntent.OpenSettings(target)
        }
        "open_website" -> params["url"]?.trim()?.takeIf { it.startsWith("https://") }?.let { url ->
            ToolIntent.OpenWebsite(url = url, displayName = url.removePrefix("https://"))
        }
        "set_alarm" -> {
            val h = params["hour24"]?.toIntOrNull()
            val m = params["minute"]?.toIntOrNull()
            val label = params["label"]?.trim()?.takeIf { it.isNotBlank() } ?: "EVE Alarm"
            if (h != null && h in 0..23 && m != null && m in 0..59) ToolIntent.SetAlarm(h, m, label) else null
        }
        "schedule_reminder" -> {
            val text = params["text"]?.trim()?.takeIf { it.isNotBlank() }
            val atMillis = params["atMillis"]?.toLongOrNull()
            val delayMin = params["delayMinutes"]?.toLongOrNull()
            when {
                text != null && atMillis != null -> ToolIntent.ScheduleReminder(text, atMillis)
                text != null && delayMin != null && delayMin in 1..10080 ->
                    ToolIntent.ScheduleReminder(text, System.currentTimeMillis() + delayMin * 60_000L)
                else -> null
            }
        }
        "save_note" -> params["content"]?.trim()?.takeIf { it.isNotBlank() }?.let { ToolIntent.SaveNote(it) }
        "list_notes" -> ToolIntent.ListNotes
        "save_memory" -> params["content"]?.trim()?.takeIf { it.isNotBlank() }?.let { ToolIntent.SaveMemory(it) }
        "retrieve_local_memory", "search_memory" -> params["query"]?.trim()?.takeIf { it.isNotBlank() }?.let { ToolIntent.SearchMemory(it) }
        "update_memory" -> {
            val target = params["targetQuery"]?.trim()?.takeIf { it.isNotBlank() }
            val newContent = params["newContent"]?.trim()?.takeIf { it.isNotBlank() }
            if (target != null && newContent != null) ToolIntent.UpdateMemory(target, newContent) else null
        }
        "delete_memory" -> params["targetQuery"]?.trim()?.takeIf { it.isNotBlank() }?.let { ToolIntent.DeleteMemory(it) }
        "list_memories" -> ToolIntent.ListMemories
        else -> null
    }

    private fun buildPendingActionForIntent(intent: ToolIntent): PendingToolAction? = when (intent) {
        is ToolIntent.PrepareSms -> smsTool?.prepareSms(intent.contactQuery, intent.messageBody)
        is ToolIntent.SaveMemory -> memoryTool?.prepareSaveMemory(intent.content)
        is ToolIntent.UpdateMemory -> memoryTool?.prepareUpdateMemory(intent.targetQuery, intent.newContent)
        is ToolIntent.DeleteMemory -> memoryTool?.prepareDeleteMemory(intent.targetQuery)
        is ToolIntent.OpenApp -> deviceActionTool?.prepareOpenApp(intent.appName)
        is ToolIntent.SetAlarm -> deviceActionTool?.prepareSetAlarm(intent.hour24, intent.minute, intent.label)
        is ToolIntent.OpenWebsite -> deviceActionTool?.prepareOpenWebsite(intent.url, intent.displayName)
        is ToolIntent.OpenSettings -> deviceActionTool?.prepareOpenSettings(intent.target)
        is ToolIntent.ShareText -> deviceActionTool?.prepareShareText(intent.content)
        is ToolIntent.CallContact -> callTool?.prepareCallContact(intent.contactName)
        is ToolIntent.CallNumber -> callTool?.prepareCallNumber(intent.phoneNumber)
        ToolIntent.RedialLastCall -> callTool?.prepareRedial()
        else -> null
    }

    fun isUnsafeActionParam(value: String): Boolean {
        if (value.length > 300) return true
        if (value.any { it.code < 32 && it != '\n' && it != '\t' }) return true
        return ACTION_INJECTION_PATTERNS.any { it.containsMatchIn(value) }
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
        private val ACTION_INJECTION_PATTERNS = listOf(
            Regex("""[`;]|&&|\|\|"""),
            Regex("""\b(rm\s+-rf|DROP\s+TABLE|DELETE\s+FROM|SELECT\s+\*|Runtime\.getRuntime|ProcessBuilder|eval\()\b""", RegexOption.IGNORE_CASE)
        )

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

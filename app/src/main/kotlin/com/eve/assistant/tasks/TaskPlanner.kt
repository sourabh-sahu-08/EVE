package com.eve.assistant.tasks

import com.eve.assistant.data.model.StructuredAction
import com.eve.assistant.tools.IntentClassifier
import com.eve.assistant.tools.ToolIntent
import com.eve.assistant.tools.ToolRegistry
import java.util.Calendar
import java.util.UUID

/**
 * Deterministic multi-step task planner supporting offline compound commands,
 * goal-driven study/exam workflows, Hindi/Hinglish phrasings, and validated
 * backend structured step lists. Never trusts external confirmation flags.
 */
class TaskPlanner(
    private val classifier: IntentClassifier = IntentClassifier(),
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {

    fun planFromUserQuery(rawQuery: String): TaskPlan? {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()

        // 1. Goal-driven preparation workflow (e.g., "Help me prepare for tomorrow's exam.")
        if (isPreparationRequest(lower)) {
            return buildPreparationPlan(trimmed, lower)
        }

        // 2. Multi-clause sequential commands ("Call Rahul and then remind me to study after the call")
        val clauses = splitCompoundClauses(trimmed)
        if (clauses.size < 2) return null

        val steps = mutableListOf<TaskStep>()
        var previousStepId: String? = null
        var previousActionType: String? = null

        for ((index, clause) in clauses.withIndex()) {
            val cleanClause = clause.trim()
            if (cleanClause.isEmpty()) continue

            val hasAfterCallPhrase = Regex(
                """\b(?:after\s+(?:the\s+)?call(?:\s+ends?)?|call\s+ke\s+baad)\b""",
                RegexOption.IGNORE_CASE
            ).containsMatchIn(cleanClause)

            val clauseWithoutCondition = cleanClause
                .replace(Regex("""\b(?:after\s+(?:the\s+)?call(?:\s+ends?)?|call\s+ke\s+baad)\b""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s{2,}"""), " ")
                .trim()

            // For post-call reminder without explicit clock time (e.g. "remind me to study after the call"),
            // synthesize a scheduled reminder starting shortly after the call condition completes.
            val intentResult = classifier.classifyWithConfidence(clauseWithoutCondition)
            var resolvedIntent = intentResult.intent
            if (hasAfterCallPhrase && resolvedIntent is ToolIntent.SaveNote) {
                resolvedIntent = ToolIntent.ScheduleReminder(
                    text = resolvedIntent.content,
                    atMillis = clockMs() + 5 * 60_000L
                )
            }

            val step = intentToTaskStep(
                index = index,
                clause = cleanClause,
                intent = resolvedIntent,
                dependsOnStepId = previousStepId,
                dependencyCondition = when {
                    previousStepId == null -> StepDependencyCondition.NONE
                    hasAfterCallPhrase || previousActionType in setOf("call_contact", "call_number", "redial_call") && hasAfterCallPhrase ->
                        StepDependencyCondition.AFTER_CALL_ENDED
                    else -> StepDependencyCondition.AFTER_PREVIOUS_SUCCESS
                },
                forceConfirmation = hasAfterCallPhrase
            ) ?: return null

            steps.add(step)
            previousStepId = step.id
            previousActionType = step.actionType
        }

        if (steps.size < 2) return null

        val now = clockMs()
        return TaskPlan(
            id = UUID.randomUUID().toString(),
            title = buildPlanTitle(trimmed),
            originalQuery = trimmed,
            state = TaskExecutionState.PENDING,
            steps = steps,
            createdAtEpochMs = now,
            updatedAtEpochMs = now
        )
    }

    /**
     * Converts validated backend [StructuredAction] steps into a local [TaskPlan].
     * Confirmation policies are ALWAYS re-enforced from [ToolRegistry]; backend flags cannot weaken them.
     */
    fun planFromBackendSteps(
        originalQuery: String,
        title: String,
        backendSteps: List<StructuredAction>
    ): TaskPlan? {
        if (backendSteps.isEmpty()) return null
        val now = clockMs()
        val builtSteps = mutableListOf<TaskStep>()
        var prevId: String? = null

        for ((idx, action) in backendSteps.withIndex()) {
            val type = action.type.trim().lowercase()
            // Cloud steps cannot query/exfiltrate local memories silently
            if (type in setOf("search_memory", "list_memories", "retrieve_local_memory")) {
                return null
            }
            val registryEntry = ToolRegistry.capabilities.firstOrNull { it.id == type }
                ?: if (type in setOf("save_note", "list_notes", "device_info")) null else return null

            val stepId = "step-${idx + 1}-${UUID.randomUUID().toString().take(6)}"
            val enforceConfirmation = registryEntry?.requiresConfirmation ?: (type == "save_memory")
            builtSteps.add(
                TaskStep(
                    id = stepId,
                    actionType = type,
                    description = "Step ${idx + 1}: ${registryEntry?.displayName ?: type}",
                    params = action.params,
                    status = TaskStepStatus.PENDING,
                    requiresConfirmation = enforceConfirmation,
                    dependsOnStepIds = listOfNotNull(prevId),
                    dependencyCondition = if (prevId != null) StepDependencyCondition.AFTER_PREVIOUS_SUCCESS else StepDependencyCondition.NONE,
                    createdAtEpochMs = now
                )
            )
            prevId = stepId
        }

        return TaskPlan(
            id = UUID.randomUUID().toString(),
            title = title.ifBlank { buildPlanTitle(originalQuery) },
            originalQuery = originalQuery,
            state = TaskExecutionState.PENDING,
            steps = builtSteps,
            createdAtEpochMs = now,
            updatedAtEpochMs = now
        )
    }

    private fun buildPreparationPlan(originalQuery: String, lower: String): TaskPlan {
        val now = clockMs()
        val subjectMatch = Regex(
            """(?:prepare\s+for\s+(?:tomorrow'?s?|kal\s+ke|my|the)?\s*)([a-zA-Z0-9\s]+?)\s*(?:exam|test|quiz|interview|assignment|presentation)""",
            RegexOption.IGNORE_CASE
        ).find(lower)
        val rawSubject = subjectMatch?.groupValues?.get(1)?.trim().orEmpty()
            .replace(Regex("""^(?:tomorrow'?s?|my|the|kal\s+ke)\s+""", RegexOption.IGNORE_CASE), "")
            .trim()

        val subjectDisplay = if (rawSubject.isNotBlank() && rawSubject !in setOf("an", "a", "for")) {
            rawSubject
        } else {
            ""
        }

        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            if (lower.contains("tomorrow") || lower.contains("kal")) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
            set(Calendar.HOUR_OF_DAY, 9)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= now) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }

        val memoryStepId = "step-1-${UUID.randomUUID().toString().take(6)}"
        val reminderStepId = "step-2-${UUID.randomUUID().toString().take(6)}"
        val reminderText = if (subjectDisplay.isNotBlank()) {
            "Study for $subjectDisplay exam"
        } else {
            "Study for tomorrow's exam"
        }
        val missingInfoHint = if (subjectDisplay.isBlank()) {
            "Which subject is your exam on, and what time would you like the study reminder?"
        } else {
            null
        }

        return TaskPlan(
            id = UUID.randomUUID().toString(),
            title = if (subjectDisplay.isNotBlank()) "Prepare: $subjectDisplay exam" else "Exam Preparation Plan",
            originalQuery = originalQuery,
            state = TaskExecutionState.PENDING,
            clarificationQuestion = missingInfoHint,
            steps = listOf(
                TaskStep(
                    id = memoryStepId,
                    actionType = "retrieve_local_memory",
                    description = "Check saved local memories for relevant exam or study notes",
                    params = mapOf("query" to listOf("exam", "study", subjectDisplay).filter { it.isNotBlank() }.joinToString(" ")),
                    status = TaskStepStatus.PENDING,
                    requiresConfirmation = false,
                    createdAtEpochMs = now
                ),
                TaskStep(
                    id = reminderStepId,
                    actionType = "schedule_reminder",
                    description = "Offer study reminder: \"$reminderText\"",
                    params = mapOf(
                        "text" to reminderText,
                        "atMillis" to cal.timeInMillis.toString()
                    ),
                    status = TaskStepStatus.PENDING,
                    // Explicit user approval required before scheduling an inferred plan reminder
                    requiresConfirmation = true,
                    dependsOnStepIds = listOf(memoryStepId),
                    dependencyCondition = StepDependencyCondition.AFTER_PREVIOUS_SUCCESS,
                    confirmationPrompt = if (missingInfoHint != null) {
                        "$missingInfoHint Or say yes to schedule \"$reminderText\" for 9:00 AM."
                    } else {
                        "Should I schedule a reminder for \"$reminderText\" at 9:00 AM?"
                    },
                    createdAtEpochMs = now
                )
            ),
            createdAtEpochMs = now,
            updatedAtEpochMs = now
        )
    }

    private fun intentToTaskStep(
        index: Int,
        clause: String,
        intent: ToolIntent,
        dependsOnStepId: String?,
        dependencyCondition: StepDependencyCondition,
        forceConfirmation: Boolean
    ): TaskStep? {
        val now = clockMs()
        val id = "step-${index + 1}-${UUID.randomUUID().toString().take(6)}"
        val deps = listOfNotNull(dependsOnStepId)

        val (actionType, params, desc) = when (intent) {
            is ToolIntent.CallContact -> Triple("call_contact", mapOf("contactName" to intent.contactName), "Call ${intent.contactName}")
            is ToolIntent.CallNumber -> Triple("call_number", mapOf("phoneNumber" to intent.phoneNumber), "Call ${intent.phoneNumber}")
            is ToolIntent.SearchContact -> Triple("search_contact", mapOf("contactName" to intent.query), "Look up contact ${intent.query}")
            ToolIntent.RedialLastCall -> Triple("redial_call", emptyMap(), "Redial last call")
            is ToolIntent.PrepareSms -> Triple("prepare_sms", mapOf("contactQuery" to intent.contactQuery, "messageBody" to intent.messageBody), "Prepare SMS to ${intent.contactQuery}")
            is ToolIntent.OpenApp -> Triple("open_app", mapOf("appName" to intent.appName), "Open ${intent.appName}")
            is ToolIntent.OpenSettings -> Triple("open_settings", mapOf("target" to intent.target.name), "Open ${intent.target.name.lowercase()} settings")
            is ToolIntent.OpenWebsite -> Triple("open_website", mapOf("url" to intent.url), "Open ${intent.displayName}")
            is ToolIntent.SetAlarm -> Triple("set_alarm", mapOf("hour24" to intent.hour24.toString(), "minute" to intent.minute.toString(), "label" to intent.label), "Set alarm for ${intent.hour24}:${intent.minute.toString().padStart(2, '0')}")
            is ToolIntent.ScheduleReminder -> Triple("schedule_reminder", mapOf("text" to intent.text, "atMillis" to intent.atMillis.toString()), "Schedule reminder: ${intent.text}")
            is ToolIntent.SaveNote -> Triple("save_note", mapOf("content" to intent.content), "Save local note: ${intent.content}")
            is ToolIntent.SaveMemory -> Triple("save_memory", mapOf("content" to intent.content), "Save personal memory: ${intent.content}")
            is ToolIntent.SearchMemory -> Triple("retrieve_local_memory", mapOf("query" to intent.query), "Search local memory for ${intent.query}")
            ToolIntent.ListMemories -> Triple("list_memories", emptyMap(), "List local memories")
            ToolIntent.GetTimeDate -> Triple("device_time_date", emptyMap(), "Check local time and date")
            ToolIntent.GetBatteryStatus -> Triple("device_battery", emptyMap(), "Check battery status")
            ToolIntent.GetStorageInfo -> Triple("device_storage", emptyMap(), "Check storage space")
            ToolIntent.GetConnectivityStatus -> Triple("device_connectivity", emptyMap(), "Check connectivity status")
            ToolIntent.GetDeviceInfo -> Triple("device_info", emptyMap(), "Check device info")
            is ToolIntent.SetFlashlight -> Triple("flashlight_control", mapOf("enabled" to intent.enabled.toString()), if (intent.enabled) "Turn on flashlight" else "Turn off flashlight")
            is ToolIntent.SetVolumePercent -> Triple("volume_control", mapOf("stream" to intent.stream.name, "percent" to intent.percent.toString()), "Set ${intent.stream.name.lowercase()} volume to ${intent.percent}%")
            else -> return null
        }

        val registryMeta = ToolRegistry.capabilities.firstOrNull { it.id == actionType }
        val mustConfirm = forceConfirmation || (registryMeta?.requiresConfirmation == true)

        return TaskStep(
            id = id,
            actionType = actionType,
            description = desc,
            params = params,
            status = TaskStepStatus.PENDING,
            requiresConfirmation = mustConfirm,
            dependsOnStepIds = deps,
            dependencyCondition = dependencyCondition,
            confirmationPrompt = if (mustConfirm && dependencyCondition == StepDependencyCondition.AFTER_CALL_ENDED) {
                "Your call ended. Should I continue with: $desc?"
            } else null,
            createdAtEpochMs = now
        )
    }

    private fun isPreparationRequest(lower: String): Boolean {
        return (lower.contains("prepare") || lower.contains("tayyari") || lower.contains("help me study")) &&
            (lower.contains("exam") || lower.contains("test") || lower.contains("quiz") || lower.contains("assignment"))
    }

    private fun splitCompoundClauses(input: String): List<String> {
        val primarySplit = input.split(
            Regex("""(?:\s+and\s+then\s+|\s+then\s+|\s+after\s+that\s+|\s+followed\s+by\s+|\s+aur\s+phir\s+|\s+uske\s+baad\s+|;\s+)""", RegexOption.IGNORE_CASE)
        ).map { it.trim() }.filter { it.isNotEmpty() }
        if (primarySplit.size >= 2) return primarySplit

        val andSplit = input.split(Regex("""\s+and\s+""", RegexOption.IGNORE_CASE))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return if (andSplit.size >= 2) andSplit else emptyList()
    }

    private fun buildPlanTitle(query: String): String {
        val trimmed = query.trim()
        return if (trimmed.length <= 44) trimmed else trimmed.take(41) + "..."
    }
}

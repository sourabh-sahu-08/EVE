package com.eve.assistant.tasks

enum class TaskStepStatus {
    PENDING,
    AWAITING_CONFIRMATION,
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED
}

enum class TaskExecutionState {
    PENDING,
    AWAITING_CONFIRMATION,
    RUNNING,
    WAITING_CONDITION,
    COMPLETED,
    PARTIALLY_COMPLETED,
    FAILED,
    CANCELLED
}

enum class StepDependencyCondition {
    NONE,
    AFTER_PREVIOUS_SUCCESS,
    AFTER_CALL_ENDED
}

/**
 * Single atomic, allowlist-validated step inside a [TaskPlan].
 */
data class TaskStep(
    val id: String,
    val actionType: String,
    val description: String,
    val params: Map<String, String> = emptyMap(),
    val status: TaskStepStatus = TaskStepStatus.PENDING,
    val requiresConfirmation: Boolean = false,
    val dependsOnStepIds: List<String> = emptyList(),
    val dependencyCondition: StepDependencyCondition = StepDependencyCondition.NONE,
    val confirmationPrompt: String? = null,
    val resultSummary: String? = null,
    val errorMessage: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val completedAtEpochMs: Long? = null
)

/**
 * Persistent multi-step execution plan tracked by [TaskOrchestrator].
 */
data class TaskPlan(
    val id: String,
    val title: String,
    val originalQuery: String,
    val state: TaskExecutionState = TaskExecutionState.PENDING,
    val steps: List<TaskStep> = emptyList(),
    val clarificationQuestion: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = createdAtEpochMs,
    val completedAtEpochMs: Long? = null
) {
    fun currentActionableStep(): TaskStep? =
        steps.firstOrNull { it.status == TaskStepStatus.AWAITING_CONFIRMATION || it.status == TaskStepStatus.RUNNING }
            ?: steps.firstOrNull { it.status == TaskStepStatus.PENDING }
}

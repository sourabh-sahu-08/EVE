package com.eve.assistant.tasks

import com.eve.assistant.calling.model.ActiveCallState
import com.eve.assistant.calling.model.CallStateEnum
import com.eve.assistant.calling.service.CallStateHolder
import com.eve.assistant.tools.PendingToolAction
import com.eve.assistant.tools.StepPreparation
import com.eve.assistant.tools.ToolExecutor
import com.eve.assistant.tools.ToolResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * Abstraction for observing Android Telecom call termination honestly without faking state.
 */
interface CallLifecycleMonitor {
    fun canObserveCallEnd(): Boolean
    val callState: StateFlow<ActiveCallState>
}

object AndroidCallLifecycleMonitor : CallLifecycleMonitor {
    override fun canObserveCallEnd(): Boolean = CallStateHolder.hasBoundService()
    override val callState: StateFlow<ActiveCallState> = CallStateHolder.callState
}

/**
 * Persists, executes, pauses, recovers, retries, and cancels multi-step [TaskPlan]s
 * through [ToolExecutor] and [com.eve.assistant.tools.ToolRegistry].
 * Prevents duplicate step execution on recovery and enforces per-step confirmation/permissions.
 */
class TaskOrchestrator(
    private val repository: TaskExecutionRepository,
    private val toolExecutor: ToolExecutor,
    private val callMonitor: CallLifecycleMonitor = AndroidCallLifecycleMonitor,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {

    private val _plans = MutableStateFlow<List<TaskPlan>>(emptyList())
    val plans: StateFlow<List<TaskPlan>> = _plans.asStateFlow()

    private val _activePlan = MutableStateFlow<TaskPlan?>(null)
    val activePlan: StateFlow<TaskPlan?> = _activePlan.asStateFlow()

    private val preparedActions = mutableMapOf<String, PendingToolAction>()
    private val callWatchJobs = mutableMapOf<String, Job>()

    init {
        recoverInterruptedPlans()
    }

    /**
     * Loads persisted tasks on startup / recreation without re-running completed or cancelled steps.
     * Any step stuck in RUNNING from an unexpected process death is safely marked FAILED with a
     * retryable explanation so duplicate execution never occurs silently.
     */
    @Synchronized
    fun recoverInterruptedPlans() {
        val loaded = repository.loadPlans()
        val recovered = loaded.map { plan ->
            if (plan.state in setOf(TaskExecutionState.COMPLETED, TaskExecutionState.CANCELLED, TaskExecutionState.FAILED)) {
                plan
            } else {
                var changed = false
                val fixedSteps = plan.steps.map { step ->
                    when (step.status) {
                        TaskStepStatus.RUNNING -> {
                            changed = true
                            step.copy(
                                status = TaskStepStatus.FAILED,
                                errorMessage = "Interrupted while running before completion. Retry safely from Tasks Dashboard.",
                                completedAtEpochMs = clockMs()
                            )
                        }
                        TaskStepStatus.AWAITING_CONFIRMATION -> {
                            // Pending lambda cannot survive process restart cleanly -> transition back to PENDING
                            // so confirming re-prepares it via ToolExecutor without skipping consent.
                            changed = true
                            step.copy(status = TaskStepStatus.PENDING)
                        }
                        else -> step
                    }
                }
                if (changed) {
                    val recomputedState = computePlanState(fixedSteps, waitingCondition = false)
                    val updated = plan.copy(
                        steps = fixedSteps,
                        state = recomputedState,
                        updatedAtEpochMs = clockMs()
                    )
                    repository.upsertPlan(updated)
                    updated
                } else {
                    plan
                }
            }
        }
        _plans.value = recovered.sortedByDescending { it.updatedAtEpochMs }
        _activePlan.value = _plans.value.firstOrNull {
            it.state !in setOf(TaskExecutionState.COMPLETED, TaskExecutionState.CANCELLED, TaskExecutionState.FAILED)
        }
    }

    @Synchronized
    fun startPlan(plan: TaskPlan): ToolResult {
        repository.upsertPlan(plan)
        refreshStateFromRepo(plan.id)
        return advancePlan(plan.id)
    }

    @Synchronized
    fun hasAwaitingConfirmation(): Boolean {
        val active = _activePlan.value ?: return false
        return active.state == TaskExecutionState.AWAITING_CONFIRMATION &&
            active.steps.any { it.status == TaskStepStatus.AWAITING_CONFIRMATION }
    }

    @Synchronized
    fun confirmActiveStep(planId: String? = _activePlan.value?.id): ToolResult {
        val targetId = planId ?: return ToolResult(false, "task_orchestrator", "No active task is waiting for confirmation.")
        val plan = repository.getPlan(targetId)
            ?: return ToolResult(false, "task_orchestrator", "That task could not be found.")
        if (plan.state == TaskExecutionState.CANCELLED) {
            return ToolResult(true, "task_orchestrator", "This task was already cancelled.")
        }

        val awaitingStep = plan.steps.firstOrNull { it.status == TaskStepStatus.AWAITING_CONFIRMATION }
            ?: return advancePlan(plan.id)

        // Duplicate-execution guard: never run an already completed or cancelled step
        val prepared = preparedActions.remove(awaitingStep.id) ?: run {
            when (val prep = toolExecutor.prepareTaskStep(awaitingStep.actionType, awaitingStep.params, forceConfirmation = awaitingStep.requiresConfirmation)) {
                is StepPreparation.NeedsConfirmation -> prep.pendingAction
                is StepPreparation.Immediate -> {
                    val doneStep = awaitingStep.copy(
                        status = TaskStepStatus.COMPLETED,
                        resultSummary = prep.result.spokenResponse,
                        completedAtEpochMs = clockMs()
                    )
                    savePlanWithUpdatedStep(plan, doneStep)
                    return continueOrSummarize(plan.id)
                }
                is StepPreparation.Rejected -> {
                    val failedStep = awaitingStep.copy(
                        status = TaskStepStatus.FAILED,
                        errorMessage = prep.reason,
                        completedAtEpochMs = clockMs()
                    )
                    val haltedPlan = cancelRemainingStepsAfterFailure(plan, failedStep)
                    return ToolResult(true, "task_orchestrator", buildExecutionSummary(haltedPlan))
                }
            }
        }

        val runningStep = awaitingStep.copy(status = TaskStepStatus.RUNNING)
        val runningPlan = savePlanWithUpdatedStep(plan, runningStep)

        val execResult = runCatching { prepared.execute() }.getOrElse { err ->
            val failed = runningStep.copy(
                status = TaskStepStatus.FAILED,
                errorMessage = err.localizedMessage ?: "Step execution failed.",
                completedAtEpochMs = clockMs()
            )
            val halted = cancelRemainingStepsAfterFailure(runningPlan, failed)
            return ToolResult(true, "task_orchestrator", buildExecutionSummary(halted))
        }

        val stepSucceeded = execResult.handled && !isFailureResponse(execResult)
        val completedStep = if (stepSucceeded) {
            runningStep.copy(
                status = TaskStepStatus.COMPLETED,
                resultSummary = execResult.spokenResponse,
                completedAtEpochMs = clockMs()
            )
        } else {
            runningStep.copy(
                status = TaskStepStatus.FAILED,
                errorMessage = execResult.spokenResponse,
                completedAtEpochMs = clockMs()
            )
        }

        val updatedPlan = savePlanWithUpdatedStep(runningPlan, completedStep)
        if (!stepSucceeded) {
            val halted = cancelRemainingStepsAfterFailure(updatedPlan, completedStep)
            return ToolResult(true, "task_orchestrator", buildExecutionSummary(halted))
        }

        return continueOrSummarize(updatedPlan.id, lastOutput = execResult.spokenResponse)
    }

    @Synchronized
    fun cancelPlan(planId: String? = _activePlan.value?.id): ToolResult {
        val targetId = planId ?: return ToolResult(false, "task_orchestrator", "No active task to cancel.")
        val plan = repository.getPlan(targetId)
            ?: return ToolResult(false, "task_orchestrator", "Task not found.")

        callWatchJobs.remove(targetId)?.cancel()
        val now = clockMs()
        val cancelledSteps = plan.steps.map { step ->
            preparedActions.remove(step.id)
            when (step.status) {
                TaskStepStatus.COMPLETED -> step
                TaskStepStatus.FAILED -> step
                else -> step.copy(
                    status = TaskStepStatus.CANCELLED,
                    errorMessage = if (step.status == TaskStepStatus.RUNNING) "Cancelled by user." else null,
                    completedAtEpochMs = now
                )
            }
        }
        val cancelledPlan = plan.copy(
            steps = cancelledSteps,
            state = TaskExecutionState.CANCELLED,
            updatedAtEpochMs = now,
            completedAtEpochMs = now
        )
        repository.upsertPlan(cancelledPlan)
        refreshStateFromRepo(null)
        return ToolResult(
            handled = true,
            toolId = "task_orchestrator",
            spokenResponse = "Cancelled remaining steps for \"${plan.title}\"."
        )
    }

    @Synchronized
    fun retryFailedStep(planId: String, stepId: String): ToolResult {
        val plan = repository.getPlan(planId)
            ?: return ToolResult(false, "task_orchestrator", "Task not found.")
        val failedStep = plan.steps.firstOrNull { it.id == stepId && it.status == TaskStepStatus.FAILED }
            ?: return ToolResult(false, "task_orchestrator", "Only failed steps can be retried.")

        val resetSteps = plan.steps.map { s ->
            when {
                s.id == failedStep.id -> s.copy(status = TaskStepStatus.PENDING, errorMessage = null, completedAtEpochMs = null)
                s.status == TaskStepStatus.CANCELLED -> s.copy(status = TaskStepStatus.PENDING, errorMessage = null, completedAtEpochMs = null)
                else -> s
            }
        }
        val reopened = plan.copy(
            steps = resetSteps,
            state = TaskExecutionState.PENDING,
            updatedAtEpochMs = clockMs(),
            completedAtEpochMs = null
        )
        repository.upsertPlan(reopened)
        refreshStateFromRepo(reopened.id)
        return advancePlan(reopened.id)
    }

    @Synchronized
    fun advancePlan(planId: String): ToolResult {
        var plan = repository.getPlan(planId)
            ?: return ToolResult(false, "task_orchestrator", "Task not found.")
        if (plan.state == TaskExecutionState.CANCELLED) {
            return ToolResult(true, "task_orchestrator", "Task is cancelled.")
        }

        val outputs = mutableListOf<String>()

        while (true) {
            plan = repository.getPlan(planId) ?: break
            val nextStep = plan.steps.firstOrNull { it.status == TaskStepStatus.PENDING } ?: break

            // Dependency check
            val unmetDeps = nextStep.dependsOnStepIds.mapNotNull { depId ->
                plan.steps.firstOrNull { it.id == depId }
            }.filter { it.status != TaskStepStatus.COMPLETED }

            if (unmetDeps.isNotEmpty()) {
                val failedDep = unmetDeps.firstOrNull { it.status in setOf(TaskStepStatus.FAILED, TaskStepStatus.CANCELLED) }
                if (failedDep != null) {
                    val skipped = nextStep.copy(
                        status = TaskStepStatus.CANCELLED,
                        errorMessage = "Dependency step did not complete.",
                        completedAtEpochMs = clockMs()
                    )
                    plan = savePlanWithUpdatedStep(plan, skipped)
                    continue
                }
                break
            }

            // Conditional Telecom call-end check
            if (nextStep.dependencyCondition == StepDependencyCondition.AFTER_CALL_ENDED) {
                val canObserve = callMonitor.canObserveCallEnd()
                val curCall = callMonitor.callState.value
                if (!canObserve) {
                    // Honest platform limitation: EVE is not bound as default dialer InCallService
                    val prompt = "I cannot observe when your call ends because EVE is not set as your active default dialer. " +
                        "Once your call finishes, confirm if I should run: ${nextStep.description}."
                    val awaiting = nextStep.copy(
                        status = TaskStepStatus.AWAITING_CONFIRMATION,
                        confirmationPrompt = nextStep.confirmationPrompt ?: prompt
                    )
                    val updated = savePlanWithUpdatedStep(plan, awaiting, forceState = TaskExecutionState.AWAITING_CONFIRMATION)
                    refreshStateFromRepo(updated.id)
                    return ToolResult(
                        handled = true,
                        toolId = "task_orchestrator",
                        spokenResponse = (outputs + prompt).joinToString(" "),
                        requiresConfirmation = true
                    )
                }

                if (curCall.isCallActive) {
                    // Observe real Telecom disconnect before transitioning this step
                    val waitingPlan = plan.copy(
                        state = TaskExecutionState.WAITING_CONDITION,
                        updatedAtEpochMs = clockMs()
                    )
                    repository.upsertPlan(waitingPlan)
                    refreshStateFromRepo(waitingPlan.id)
                    watchCallEndForPlan(waitingPlan.id, nextStep.id)
                    val waitMsg = "Waiting for the active call to finish before running: ${nextStep.description}."
                    return ToolResult(
                        handled = true,
                        toolId = "task_orchestrator",
                        spokenResponse = (outputs + waitMsg).joinToString(" ")
                    )
                }
                // Call already ended -> enforce step confirmation if required
            }

            // Validate & prepare via ToolExecutor + ToolRegistry (never bypasses allowlist or permissions)
            when (val prep = toolExecutor.prepareTaskStep(nextStep.actionType, nextStep.params, forceConfirmation = nextStep.requiresConfirmation)) {
                is StepPreparation.Rejected -> {
                    val failedStep = nextStep.copy(
                        status = TaskStepStatus.FAILED,
                        errorMessage = prep.reason,
                        completedAtEpochMs = clockMs()
                    )
                    val halted = cancelRemainingStepsAfterFailure(plan, failedStep)
                    return ToolResult(true, "task_orchestrator", buildExecutionSummary(halted, outputs))
                }
                is StepPreparation.NeedsConfirmation -> {
                    preparedActions[nextStep.id] = prep.pendingAction
                    val prompt = nextStep.confirmationPrompt ?: prep.pendingAction.confirmationPrompt
                    val awaiting = nextStep.copy(
                        status = TaskStepStatus.AWAITING_CONFIRMATION,
                        confirmationPrompt = prompt
                    )
                    val updated = savePlanWithUpdatedStep(plan, awaiting, forceState = TaskExecutionState.AWAITING_CONFIRMATION)
                    refreshStateFromRepo(updated.id)
                    val combinedPrompt = if (outputs.isEmpty()) prompt else (outputs + prompt).joinToString(" ")
                    return ToolResult(
                        handled = true,
                        toolId = "task_orchestrator",
                        spokenResponse = combinedPrompt,
                        requiresConfirmation = true
                    )
                }
                is StepPreparation.Immediate -> {
                    if (nextStep.requiresConfirmation) {
                        // Plan-level policy required confirmation even if tool capability defaulted false (e.g., exam reminder offer)
                        val prompt = nextStep.confirmationPrompt ?: "Should I execute: ${nextStep.description}?"
                        val awaiting = nextStep.copy(
                            status = TaskStepStatus.AWAITING_CONFIRMATION,
                            confirmationPrompt = prompt
                        )
                        val updated = savePlanWithUpdatedStep(plan, awaiting, forceState = TaskExecutionState.AWAITING_CONFIRMATION)
                        refreshStateFromRepo(updated.id)
                        val combinedPrompt = if (outputs.isEmpty()) prompt else (outputs + prompt).joinToString(" ")
                        return ToolResult(
                            handled = true,
                            toolId = "task_orchestrator",
                            spokenResponse = combinedPrompt,
                            requiresConfirmation = true
                        )
                    }
                    val completed = nextStep.copy(
                        status = TaskStepStatus.COMPLETED,
                        resultSummary = prep.result.spokenResponse,
                        completedAtEpochMs = clockMs()
                    )
                    outputs.add(prep.result.spokenResponse)
                    plan = savePlanWithUpdatedStep(plan, completed)
                }
            }
        }

        val finalPlan = repository.getPlan(planId) ?: plan
        refreshStateFromRepo(null)
        return ToolResult(
            handled = true,
            toolId = "task_orchestrator",
            spokenResponse = buildExecutionSummary(finalPlan, outputs)
        )
    }

    private fun watchCallEndForPlan(planId: String, waitingStepId: String) {
        if (callWatchJobs[planId]?.isActive == true) return
        callWatchJobs[planId] = scope.launch {
            callMonitor.callState.collect { activeState ->
                when (activeState.callState) {
                    CallStateEnum.DISCONNECTED, CallStateEnum.IDLE -> {
                        callWatchJobs.remove(planId)?.cancel()
                        onObservedCallTerminal(planId, waitingStepId, callSucceeded = true, reason = null)
                    }
                    CallStateEnum.REJECTED, CallStateEnum.FAILED -> {
                        callWatchJobs.remove(planId)?.cancel()
                        onObservedCallTerminal(
                            planId,
                            waitingStepId,
                            callSucceeded = false,
                            reason = activeState.errorMessage ?: "The call did not connect (${activeState.callState.name.lowercase()})."
                        )
                    }
                    else -> Unit
                }
            }
        }
    }

    @Synchronized
    internal fun onObservedCallTerminal(
        planId: String,
        waitingStepId: String,
        callSucceeded: Boolean,
        reason: String?
    ) {
        val plan = repository.getPlan(planId) ?: return
        if (plan.state != TaskExecutionState.WAITING_CONDITION) return
        val step = plan.steps.firstOrNull { it.id == waitingStepId } ?: return
        if (step.status != TaskStepStatus.PENDING) return

        if (!callSucceeded) {
            val cancelledStep = step.copy(
                status = TaskStepStatus.CANCELLED,
                errorMessage = reason ?: "Call did not complete.",
                completedAtEpochMs = clockMs()
            )
            savePlanWithUpdatedStep(plan, cancelledStep, forceState = TaskExecutionState.PARTIALLY_COMPLETED)
            refreshStateFromRepo(null)
            return
        }

        // Transition step to awaiting confirmation or advance cleanly
        advancePlan(planId)
    }

    private fun continueOrSummarize(planId: String, lastOutput: String? = null): ToolResult {
        val next = advancePlan(planId)
        val combined = if (!lastOutput.isNullOrBlank() && !next.spokenResponse.contains(lastOutput)) {
            "$lastOutput ${next.spokenResponse}"
        } else {
            next.spokenResponse
        }
        return next.copy(spokenResponse = combined.trim())
    }

    private fun savePlanWithUpdatedStep(
        plan: TaskPlan,
        updatedStep: TaskStep,
        forceState: TaskExecutionState? = null
    ): TaskPlan {
        val newSteps = plan.steps.map { if (it.id == updatedStep.id) updatedStep else it }
        val newState = forceState ?: computePlanState(newSteps, waitingCondition = false)
        val now = clockMs()
        val isTerminal = newState in setOf(
            TaskExecutionState.COMPLETED,
            TaskExecutionState.FAILED,
            TaskExecutionState.PARTIALLY_COMPLETED,
            TaskExecutionState.CANCELLED
        )
        val updated = plan.copy(
            steps = newSteps,
            state = newState,
            updatedAtEpochMs = now,
            completedAtEpochMs = if (isTerminal) now else null
        )
        repository.upsertPlan(updated)
        refreshStateFromRepo(if (isTerminal) null else updated.id)
        return updated
    }

    private fun cancelRemainingStepsAfterFailure(plan: TaskPlan, failedStep: TaskStep): TaskPlan {
        val now = clockMs()
        var seenFailed = false
        val newSteps = plan.steps.map { step ->
            if (step.id == failedStep.id) {
                seenFailed = true
                failedStep
            } else if (seenFailed && step.status == TaskStepStatus.PENDING) {
                preparedActions.remove(step.id)
                step.copy(
                    status = TaskStepStatus.CANCELLED,
                    errorMessage = "Cancelled because a previous step failed.",
                    completedAtEpochMs = now
                )
            } else {
                step
            }
        }
        val state = computePlanState(newSteps, waitingCondition = false)
        val updated = plan.copy(
            steps = newSteps,
            state = state,
            updatedAtEpochMs = now,
            completedAtEpochMs = now
        )
        repository.upsertPlan(updated)
        refreshStateFromRepo(null)
        return updated
    }

    private fun computePlanState(steps: List<TaskStep>, waitingCondition: Boolean): TaskExecutionState {
        if (waitingCondition) return TaskExecutionState.WAITING_CONDITION
        if (steps.any { it.status == TaskStepStatus.AWAITING_CONFIRMATION }) return TaskExecutionState.AWAITING_CONFIRMATION
        if (steps.any { it.status == TaskStepStatus.RUNNING }) return TaskExecutionState.RUNNING
        if (steps.any { it.status == TaskStepStatus.PENDING }) return TaskExecutionState.PENDING

        val completedCount = steps.count { it.status == TaskStepStatus.COMPLETED }
        val failedCount = steps.count { it.status == TaskStepStatus.FAILED }
        val cancelledCount = steps.count { it.status == TaskStepStatus.CANCELLED }

        return when {
            failedCount > 0 && completedCount > 0 -> TaskExecutionState.PARTIALLY_COMPLETED
            failedCount > 0 -> TaskExecutionState.FAILED
            cancelledCount == steps.size -> TaskExecutionState.CANCELLED
            cancelledCount > 0 && completedCount > 0 -> TaskExecutionState.PARTIALLY_COMPLETED
            else -> TaskExecutionState.COMPLETED
        }
    }

    private fun buildExecutionSummary(plan: TaskPlan, latestOutputs: List<String> = emptyList()): String {
        val completed = plan.steps.filter { it.status == TaskStepStatus.COMPLETED }
        val failed = plan.steps.filter { it.status == TaskStepStatus.FAILED }
        val cancelled = plan.steps.filter { it.status == TaskStepStatus.CANCELLED }

        if (failed.isEmpty() && cancelled.isEmpty() && latestOutputs.isNotEmpty()) {
            return latestOutputs.joinToString(" ")
        }

        val parts = mutableListOf<String>()
        if (completed.isNotEmpty()) {
            parts.add("Completed: " + completed.joinToString("; ") { it.resultSummary ?: it.description })
        }
        if (failed.isNotEmpty()) {
            parts.add("Failed: " + failed.joinToString("; ") { "${it.description} (${it.errorMessage ?: "error"})" })
        }
        if (cancelled.isNotEmpty()) {
            parts.add("Cancelled ${cancelled.size} pending step(s).")
        }
        return parts.joinToString(" ").ifBlank { "Task updated: ${plan.state.name.lowercase()}." }
    }

    private fun isFailureResponse(result: ToolResult): Boolean {
        val msg = result.spokenResponse.lowercase()
        return msg.contains("permission is required") ||
            msg.contains("couldn't find") ||
            msg.contains("failed") ||
            msg.contains("unavailable")
    }

    @Synchronized
    fun clearFinishedPlans() {
        val toRemove = repository.loadPlans().filter {
            it.state in setOf(
                TaskExecutionState.COMPLETED,
                TaskExecutionState.FAILED,
                TaskExecutionState.PARTIALLY_COMPLETED,
                TaskExecutionState.CANCELLED
            )
        }
        toRemove.forEach { repository.deletePlan(it.id) }
        refreshStateFromRepo(_activePlan.value?.id)
    }

    @Synchronized
    fun clearAll() {
        callWatchJobs.values.forEach { it.cancel() }
        callWatchJobs.clear()
        preparedActions.clear()
        repository.clearAll()
        refreshStateFromRepo(null)
    }

    private fun refreshStateFromRepo(preferredActiveId: String?) {
        val all = repository.loadPlans()
        _plans.value = all
        _activePlan.value = if (preferredActiveId != null) {
            all.firstOrNull { it.id == preferredActiveId }
        } else {
            all.firstOrNull {
                it.state in setOf(
                    TaskExecutionState.AWAITING_CONFIRMATION,
                    TaskExecutionState.RUNNING,
                    TaskExecutionState.WAITING_CONDITION,
                    TaskExecutionState.PENDING
                )
            }
        }
    }
}

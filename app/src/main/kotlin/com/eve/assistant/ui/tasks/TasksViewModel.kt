package com.eve.assistant.ui.tasks

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.eve.assistant.tasks.TaskExecutionRepository
import com.eve.assistant.tasks.TaskExecutionState
import com.eve.assistant.tasks.TaskOrchestrator
import com.eve.assistant.tasks.TaskOrchestratorProvider
import com.eve.assistant.tasks.TaskPlan
import com.eve.assistant.tasks.TaskStepStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class TaskDashboardFilter(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    PENDING_CONFIRMATION("Confirmations"),
    COMPLETED("Completed"),
    FAILED("Failed"),
    CANCELLED("Cancelled")
}

data class TasksUiState(
    val plans: List<TaskPlan> = emptyList(),
    val filteredPlans: List<TaskPlan> = emptyList(),
    val selectedFilter: TaskDashboardFilter = TaskDashboardFilter.ALL,
    val statusMessage: String? = null
) {
    val activeCount: Int get() = plans.count {
        it.state in setOf(TaskExecutionState.PENDING, TaskExecutionState.RUNNING, TaskExecutionState.WAITING_CONDITION)
    }
    val confirmationCount: Int get() = plans.count { it.state == TaskExecutionState.AWAITING_CONFIRMATION }
    val completedCount: Int get() = plans.count { it.state == TaskExecutionState.COMPLETED }
    val failedCount: Int get() = plans.count {
        it.state in setOf(TaskExecutionState.FAILED, TaskExecutionState.PARTIALLY_COMPLETED)
    }
    val cancelledCount: Int get() = plans.count { it.state == TaskExecutionState.CANCELLED }
}

/**
 * ViewModel powering EVE's multi-step Task Orchestration Dashboard.
 * Every control delegates strictly through [TaskOrchestrator] -> [com.eve.assistant.tools.ToolExecutor].
 */
class TasksViewModel @JvmOverloads constructor(
    application: Application,
    private val repositoryOverride: TaskExecutionRepository? = null,
    private val orchestratorOverride: TaskOrchestrator? = null
) : AndroidViewModel(application) {

    private val orchestrator: TaskOrchestrator by lazy {
        orchestratorOverride ?: if (repositoryOverride != null) {
            TaskOrchestrator(
                repository = repositoryOverride,
                toolExecutor = com.eve.assistant.tools.ToolExecutor.createAndroidDefault(getApplication())
            )
        } else {
            TaskOrchestratorProvider.getOrchestrator(getApplication())
        }
    }

    private val _uiState = MutableStateFlow(TasksUiState())
    val uiState: StateFlow<TasksUiState> = _uiState.asStateFlow()

    init {
        orchestrator.plans
            .onEach { list ->
                _uiState.update { current ->
                    current.copy(
                        plans = list,
                        filteredPlans = applyFilter(list, current.selectedFilter)
                    )
                }
            }
            .launchIn(viewModelScope)
    }

    fun setFilter(filter: TaskDashboardFilter) {
        _uiState.update { current ->
            current.copy(
                selectedFilter = filter,
                filteredPlans = applyFilter(current.plans, filter)
            )
        }
    }

    fun refresh() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { orchestrator.recoverInterruptedPlans() }
        }
    }

    fun confirmStep(planId: String) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { orchestrator.confirmActiveStep(planId) }
            _uiState.update { it.copy(statusMessage = result.spokenResponse) }
        }
    }

    fun cancelPlan(planId: String) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { orchestrator.cancelPlan(planId) }
            _uiState.update { it.copy(statusMessage = result.spokenResponse) }
        }
    }

    fun retryStep(planId: String, stepId: String) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { orchestrator.retryFailedStep(planId, stepId) }
            _uiState.update { it.copy(statusMessage = result.spokenResponse) }
        }
    }

    fun clearFinished() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { orchestrator.clearFinishedPlans() }
            _uiState.update { it.copy(statusMessage = "Cleared finished task records.") }
        }
    }

    fun clearMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun applyFilter(plans: List<TaskPlan>, filter: TaskDashboardFilter): List<TaskPlan> = when (filter) {
        TaskDashboardFilter.ALL -> plans
        TaskDashboardFilter.ACTIVE -> plans.filter {
            it.state in setOf(TaskExecutionState.PENDING, TaskExecutionState.RUNNING, TaskExecutionState.WAITING_CONDITION)
        }
        TaskDashboardFilter.PENDING_CONFIRMATION -> plans.filter { it.state == TaskExecutionState.AWAITING_CONFIRMATION }
        TaskDashboardFilter.COMPLETED -> plans.filter { it.state == TaskExecutionState.COMPLETED }
        TaskDashboardFilter.FAILED -> plans.filter {
            it.state in setOf(TaskExecutionState.FAILED, TaskExecutionState.PARTIALLY_COMPLETED) ||
                it.steps.any { s -> s.status == TaskStepStatus.FAILED }
        }
        TaskDashboardFilter.CANCELLED -> plans.filter { it.state == TaskExecutionState.CANCELLED }
    }
}

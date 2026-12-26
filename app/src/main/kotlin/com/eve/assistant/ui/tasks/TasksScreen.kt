package com.eve.assistant.ui.tasks

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eve.assistant.tasks.StepDependencyCondition
import com.eve.assistant.tasks.TaskExecutionState
import com.eve.assistant.tasks.TaskPlan
import com.eve.assistant.tasks.TaskStep
import com.eve.assistant.tasks.TaskStepStatus
import com.eve.assistant.ui.components.EveIcons
import com.eve.assistant.ui.components.GlassCard
import com.eve.assistant.ui.theme.BackgroundGradient
import com.eve.assistant.ui.theme.CyberViolet
import com.eve.assistant.ui.theme.ElectricCyan
import com.eve.assistant.ui.theme.SpaceBlack
import com.eve.assistant.ui.theme.StateError
import com.eve.assistant.ui.theme.StateListening
import com.eve.assistant.ui.theme.StateSuccess
import com.eve.assistant.ui.theme.StateThinking
import com.eve.assistant.ui.theme.TextPrimary
import com.eve.assistant.ui.theme.TextSecondary
import com.eve.assistant.ui.theme.TextTertiary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksScreen(
    onNavigateBack: () -> Unit,
    viewModel: TasksViewModel,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(BackgroundGradient)
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Text(
                            text = "Task Orchestration",
                            color = TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack) {
                            Icon(EveIcons.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                        }
                    },
                    actions = {
                        IconButton(onClick = viewModel::refresh) {
                            Icon(EveIcons.Refresh, contentDescription = "Refresh tasks", tint = ElectricCyan)
                        }
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = Color.Transparent)
                )
            }
        ) { innerPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${uiState.plans.size} Task Plans Tracked",
                                    color = TextPrimary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                OutlinedButton(
                                    onClick = viewModel::clearFinished,
                                    enabled = uiState.completedCount + uiState.failedCount + uiState.cancelledCount > 0,
                                    border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.45f))
                                ) {
                                    Text("Clear Finished", color = ElectricCyan, fontSize = 11.sp)
                                }
                            }
                            Text(
                                text = "Active: ${uiState.activeCount}  •  Confirmations: ${uiState.confirmationCount}  •  Completed: ${uiState.completedCount}  •  Failed: ${uiState.failedCount}  •  Cancelled: ${uiState.cancelledCount}",
                                color = TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }
                }

                uiState.statusMessage?.let { msg ->
                    item {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = viewModel::clearMessage),
                            shape = RoundedCornerShape(12.dp),
                            color = ElectricCyan.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.45f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(msg, color = TextPrimary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                Text("Dismiss", color = ElectricCyan, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TaskDashboardFilter.entries.forEach { filter ->
                            FilterChip(
                                selected = uiState.selectedFilter == filter,
                                onClick = { viewModel.setFilter(filter) },
                                label = { Text(filter.label, fontSize = 12.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = ElectricCyan.copy(alpha = 0.22f),
                                    selectedLabelColor = ElectricCyan,
                                    labelColor = TextSecondary
                                )
                            )
                        }
                    }
                }

                if (uiState.filteredPlans.isEmpty()) {
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(EveIcons.Info, contentDescription = null, tint = ElectricCyan)
                                Text(
                                    text = "No task plans match this filter yet. Try a multi-step command like \"Call Rahul and then remind me to study after the call\" or \"Help me prepare for tomorrow's exam\".",
                                    color = TextSecondary,
                                    fontSize = 13.sp
                                )
                            }
                        }
                    }
                } else {
                    items(uiState.filteredPlans, key = { it.id }) { plan ->
                        TaskPlanCard(
                            plan = plan,
                            onConfirm = { viewModel.confirmStep(plan.id) },
                            onCancel = { viewModel.cancelPlan(plan.id) },
                            onRetryStep = { stepId -> viewModel.retryStep(plan.id, stepId) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskPlanCard(
    plan: TaskPlan,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onRetryStep: (String) -> Unit
) {
    val (stateLabel, stateColor) = when (plan.state) {
        TaskExecutionState.COMPLETED -> "Completed" to StateSuccess
        TaskExecutionState.AWAITING_CONFIRMATION -> "Awaiting Confirmation" to StateListening
        TaskExecutionState.WAITING_CONDITION -> "Waiting on Condition" to StateThinking
        TaskExecutionState.RUNNING -> "Running" to ElectricCyan
        TaskExecutionState.PENDING -> "Pending" to ElectricCyan
        TaskExecutionState.PARTIALLY_COMPLETED -> "Partial / Failed" to CyberViolet
        TaskExecutionState.FAILED -> "Failed" to StateError
        TaskExecutionState.CANCELLED -> "Cancelled" to TextTertiary
    }

    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = plan.title,
                    color = TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = stateColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = stateLabel,
                        color = stateColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Text(
                text = "Request: \"${plan.originalQuery}\"",
                color = TextSecondary,
                fontSize = 12.sp
            )

            plan.clarificationQuestion?.let { q ->
                Text(
                    text = "Clarification note: $q",
                    color = ElectricCyan,
                    fontSize = 12.sp
                )
            }

            plan.steps.forEachIndexed { idx, step ->
                TaskStepRow(
                    index = idx + 1,
                    step = step,
                    onRetry = { onRetryStep(step.id) }
                )
            }

            Text(
                text = "Created ${formatTimestamp(plan.createdAtEpochMs)}" +
                    (plan.completedAtEpochMs?.let { "  •  Finished ${formatTimestamp(it)}" } ?: ""),
                color = TextTertiary,
                fontSize = 10.sp
            )

            val isActiveOrWaiting = plan.state in setOf(
                TaskExecutionState.PENDING,
                TaskExecutionState.AWAITING_CONFIRMATION,
                TaskExecutionState.RUNNING,
                TaskExecutionState.WAITING_CONDITION
            )
            if (isActiveOrWaiting) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, StateError.copy(alpha = 0.6f))
                    ) {
                        Text("Cancel Task", color = StateError, fontSize = 12.sp)
                    }
                    if (plan.state == TaskExecutionState.AWAITING_CONFIRMATION) {
                        Button(
                            onClick = onConfirm,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ElectricCyan,
                                contentColor = SpaceBlack
                            )
                        ) {
                            Text("Approve Step", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskStepRow(
    index: Int,
    step: TaskStep,
    onRetry: () -> Unit
) {
    val accent = when (step.status) {
        TaskStepStatus.COMPLETED -> StateSuccess
        TaskStepStatus.AWAITING_CONFIRMATION -> StateListening
        TaskStepStatus.RUNNING -> ElectricCyan
        TaskStepStatus.PENDING -> TextSecondary
        TaskStepStatus.FAILED -> StateError
        TaskStepStatus.CANCELLED -> TextTertiary
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = Color.White.copy(alpha = 0.04f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.25f))
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$index. ${step.description}",
                    color = TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = step.status.name.replace('_', ' '),
                    color = accent,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            if (step.dependencyCondition == StepDependencyCondition.AFTER_CALL_ENDED) {
                Text(
                    text = "Condition: Waits for active phone call to end (requires Dialer role to observe automatically).",
                    color = TextTertiary,
                    fontSize = 11.sp
                )
            }

            step.confirmationPrompt?.takeIf { step.status == TaskStepStatus.AWAITING_CONFIRMATION }?.let { prompt ->
                Text(text = prompt, color = StateListening, fontSize = 11.sp)
            }
            step.resultSummary?.let { summary ->
                Text(text = summary, color = StateSuccess, fontSize = 11.sp)
            }
            step.errorMessage?.let { err ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = err, color = StateError, fontSize = 11.sp, modifier = Modifier.weight(1f))
                    if (step.status == TaskStepStatus.FAILED) {
                        TextButton(onClick = onRetry) {
                            Text("Retry", color = ElectricCyan, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}

private fun formatTimestamp(epochMs: Long): String {
    return SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()).format(Date(epochMs))
}

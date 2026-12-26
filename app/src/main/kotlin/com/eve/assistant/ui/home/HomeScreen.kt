package com.eve.assistant.ui.home

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.eve.assistant.tasks.TaskExecutionState
import com.eve.assistant.tasks.TaskStepStatus
import com.eve.assistant.ui.components.EveIcons
import com.eve.assistant.ui.components.EveTopAppBar
import com.eve.assistant.ui.components.GlassCard
import com.eve.assistant.ui.components.GlowingOrb
import com.eve.assistant.ui.components.MicInteractionButton
import com.eve.assistant.ui.components.WaveformVisualizer
import com.eve.assistant.ui.theme.BackgroundGradient
import com.eve.assistant.ui.theme.CyberViolet
import com.eve.assistant.ui.theme.ElectricCyan
import com.eve.assistant.ui.theme.GlassBorder
import com.eve.assistant.ui.theme.GlassSurface
import com.eve.assistant.ui.theme.SpaceBlack
import com.eve.assistant.ui.theme.StateError
import com.eve.assistant.ui.theme.StateListening
import com.eve.assistant.ui.theme.StateSpeaking
import com.eve.assistant.ui.theme.StateThinking
import com.eve.assistant.ui.theme.TextPrimary
import com.eve.assistant.ui.theme.TextSecondary
import com.eve.assistant.ui.theme.TextTertiary

/**
 * Premium Home Screen interface for EVE.
 * Connects the real speech recognition engine, real text-to-speech synthesis,
 * central glowing AI orb, dynamic waveform equalizer, and conversation preview.
 */
@Composable
fun HomeScreen(
    onNavigateToHistory: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToTasks: () -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: HomeViewModel = viewModel()
) {
    val context = LocalContext.current
    val hapticFeedback = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    // Initialize speech & TTS managers with application context
    DisposableEffect(context) {
        viewModel.attachContext(context)
        onDispose { }
    }

    // Safeguard audio lifecycle: stop recordings & speech when backgrounded
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_PAUSE) {
                viewModel.onAppBackgrounded()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Runtime Permission Launcher for RECORD_AUDIO
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            viewModel.onPermissionGranted()
        } else {
            viewModel.onPermissionDenied()
        }
    }

    val hasMicPermission = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = SpaceBlack,
        topBar = {
            EveTopAppBar(
                connectionStatus = uiState.connectionStatus,
                onHistoryClick = onNavigateToHistory,
                onSettingsClick = onNavigateToSettings
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(BackgroundGradient)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // 1. Greeting & Branding Section
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(top = 8.dp)
                ) {
                    Text(
                        text = uiState.greeting,
                        color = TextSecondary,
                        fontSize = 15.sp,
                        letterSpacing = 0.8.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "How can I assist you?",
                        color = TextPrimary,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // 2. Central Animated Glowing Orb
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(vertical = 12.dp)
                ) {
                    GlowingOrb(
                        eveState = uiState.eveState,
                        size = 250.dp,
                        onClick = {
                            viewModel.onMicClicked(
                                hasPermission = hasMicPermission,
                                onRequestPermission = {
                                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            )
                        }
                    )
                }

                // 3. Voice Status & State Indicator
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Status Badge
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(GlassSurface)
                            .border(1.dp, GlassBorder, RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        val stateColor = when (uiState.eveState) {
                            EveState.IDLE -> ElectricCyan
                            EveState.LISTENING -> StateListening
                            EveState.THINKING -> StateThinking
                            EveState.SPEAKING -> StateSpeaking
                            EveState.ERROR -> StateError
                        }

                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(stateColor)
                        )

                        Text(
                            text = uiState.statusMessage.uppercase(),
                            color = stateColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.2.sp
                        )
                    }

                    // 4. Waveform Audio Visualizer (modulated by real RMS decibels during listening)
                    WaveformVisualizer(
                        eveState = uiState.eveState,
                        audioRmsLevel = uiState.audioRmsLevel,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                // 4.5 Per-Request Cloud Memory Sharing Consent Card (never auto-discloses memories)
                AnimatedVisibility(
                    visible = uiState.pendingCloudMemoryConsent != null,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    uiState.pendingCloudMemoryConsent?.let { consent ->
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "CLOUD MEMORY CONSENT REQUIRED",
                                    color = ElectricCyan,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                )
                                Text(
                                    text = "Select which local memories may be sent to the AI provider for this single request. Declining keeps every memory strictly on-device.",
                                    color = TextSecondary,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp
                                )
                                consent.candidateMemories.forEach { memory ->
                                    val isSelected = memory.id in consent.selectedMemoryIds
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable { viewModel.toggleCloudMemorySelection(memory.id) }
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Checkbox(
                                            checked = isSelected,
                                            onCheckedChange = { viewModel.toggleCloudMemorySelection(memory.id) },
                                            colors = CheckboxDefaults.colors(
                                                checkedColor = ElectricCyan,
                                                checkmarkColor = SpaceBlack
                                            )
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = memory.text,
                                                color = TextPrimary,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                            Text(
                                                text = memory.category.displayName,
                                                color = TextTertiary,
                                                fontSize = 10.sp
                                            )
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = { viewModel.confirmCloudMemoryConsent(shareSelected = false) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Ask Without Memories", fontSize = 12.sp, color = TextPrimary)
                                    }
                                    Button(
                                        onClick = { viewModel.confirmCloudMemoryConsent(shareSelected = true) },
                                        enabled = consent.selectedMemoryIds.isNotEmpty(),
                                        modifier = Modifier.weight(1f),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = ElectricCyan,
                                            contentColor = SpaceBlack
                                        )
                                    ) {
                                        Text("Share (${consent.selectedMemoryIds.size})", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }
                }

                // 4.6 Active Multi-Step Task Plan Card
                AnimatedVisibility(
                    visible = uiState.activeTaskPlan != null,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    uiState.activeTaskPlan?.let { plan ->
                        val completedSteps = plan.steps.count { it.status == TaskStepStatus.COMPLETED }
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp),
                            shape = RoundedCornerShape(18.dp),
                            onClick = onNavigateToTasks
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "ACTIVE TASK PLAN ($completedSteps/${plan.steps.size})",
                                        color = ElectricCyan,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.sp
                                    )
                                    Text(
                                        text = "Open Dashboard",
                                        color = ElectricCyan,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.clickable(onClick = onNavigateToTasks)
                                    )
                                }
                                Text(
                                    text = plan.title,
                                    color = TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                plan.currentActionableStep()?.let { step ->
                                    Text(
                                        text = step.confirmationPrompt ?: step.description,
                                        color = TextSecondary,
                                        fontSize = 12.sp
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = viewModel::cancelActiveTaskPlan,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Cancel Task", fontSize = 12.sp, color = StateError)
                                    }
                                    if (plan.state == TaskExecutionState.AWAITING_CONFIRMATION) {
                                        Button(
                                            onClick = viewModel::confirmActiveTaskStep,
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

                // 5. Conversation Preview Card
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    onClick = onNavigateToHistory
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "LATEST VOICE SESSION",
                                color = TextTertiary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 1.0.sp
                            )
                            Icon(
                                imageVector = EveIcons.ChevronRight,
                                contentDescription = "View History",
                                tint = TextTertiary,
                                modifier = Modifier.size(16.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Streaming partial transcript while actively recognizing
                        if (uiState.partialTranscript != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(StateListening)
                                )
                                Text(
                                    text = "\"${uiState.partialTranscript}...\"",
                                    color = ElectricCyan,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        } else if (uiState.lastUserQuery != null && uiState.lastEveResponse != null) {
                            Text(
                                text = "\"${uiState.lastUserQuery}\"",
                                color = TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = uiState.lastEveResponse ?: "",
                                color = TextSecondary,
                                fontSize = 13.sp,
                                maxLines = 4
                            )

                            if (uiState.activeProvider != null) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(ElectricCyan.copy(alpha = 0.15f))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = "${uiState.activeProvider?.uppercase()} · ${uiState.activeModel}",
                                            color = ElectricCyan,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    if (uiState.providerLatencyMs != null) {
                                        Text(
                                            text = "${uiState.providerLatencyMs}ms",
                                            color = TextTertiary,
                                            fontSize = 10.sp
                                        )
                                    }
                                    if (uiState.fallbackCount > 0) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(CyberViolet.copy(alpha = 0.2f))
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = "Fallback #${uiState.fallbackCount}",
                                                color = CyberViolet,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            Text(
                                text = "Tap the microphone to speak. Real Android Speech-to-Text and TTS are active.",
                                color = TextSecondary,
                                fontSize = 13.sp,
                                lineHeight = 18.sp
                            )
                        }
                    }
                }

                // 6. Error Banner (Animated Visibility)
                AnimatedVisibility(
                    visible = uiState.eveState == EveState.ERROR && uiState.errorMessage != null,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    GlassCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp),
                        backgroundColor = Color(0x33DC2626),
                        borderGradient = androidx.compose.ui.graphics.Brush.linearGradient(
                            listOf(StateError, Color(0x44DC2626))
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = EveIcons.ErrorOutline,
                                contentDescription = "Error",
                                tint = StateError
                            )
                            Text(
                                text = uiState.errorMessage ?: "An unexpected error occurred",
                                color = Color.White,
                                fontSize = 12.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = EveIcons.Refresh,
                                contentDescription = "Retry",
                                tint = ElectricCyan,
                                modifier = Modifier
                                    .size(20.dp)
                                    .clickable {
                                        viewModel.onMicClicked(
                                            hasPermission = hasMicPermission,
                                            onRequestPermission = {
                                                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                            }
                                        )
                                    }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // 7. Testing Controls Row (Local TTS & State Preview)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "DIAGNOSTIC PIPELINE",
                            color = TextTertiary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.0.sp
                        )

                        // Explicit local TTS test button
                        Button(
                            onClick = { viewModel.testTtsSpeech() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CyberViolet.copy(alpha = 0.25f),
                                contentColor = ElectricCyan
                            ),
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                horizontal = 10.dp,
                                vertical = 4.dp
                            )
                        ) {
                            Icon(
                                imageVector = EveIcons.RecordVoiceOver,
                                contentDescription = null,
                                tint = ElectricCyan,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Test Local TTS",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        EveState.values().forEach { state ->
                            val isSelected = uiState.eveState == state
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSelected) ElectricCyan.copy(alpha = 0.22f) else GlassSurface)
                                    .border(
                                        width = 1.dp,
                                        color = if (isSelected) ElectricCyan else GlassBorder,
                                        shape = RoundedCornerShape(10.dp)
                                    )
                                    .clickable { viewModel.setEveState(state) }
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = state.name.take(4),
                                    color = if (isSelected) ElectricCyan else TextTertiary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // 8. Large Central Tactile Microphone Button
                MicInteractionButton(
                    eveState = uiState.eveState,
                    onClick = {
                        if (uiState.isHapticFeedbackEnabled) {
                            hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        viewModel.onMicClicked(
                            hasPermission = hasMicPermission,
                            onRequestPermission = {
                                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        )
                    },
                    size = 80.dp
                )

                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

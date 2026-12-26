package com.eve.assistant.ui.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eve.assistant.ui.components.EveIcons
import com.eve.assistant.ui.components.GlassCard
import com.eve.assistant.ui.theme.BackgroundGradient
import com.eve.assistant.ui.theme.ElectricCyan
import com.eve.assistant.ui.theme.GlassSurface
import com.eve.assistant.ui.theme.SpaceBlack
import com.eve.assistant.ui.theme.StateError
import com.eve.assistant.ui.theme.StateSuccess
import com.eve.assistant.ui.theme.TextPrimary
import com.eve.assistant.ui.theme.TextSecondary
import com.eve.assistant.ui.theme.TextTertiary
import com.eve.assistant.wakeword.WakeWordState

/**
 * Main Assistant Settings screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onNavigateBack: () -> Unit,
    onNavigateToVoiceSettings: () -> Unit,
    onNavigateToPrivacy: () -> Unit,
    onNavigateToUsage: () -> Unit = {},
    onNavigateToCallManagement: () -> Unit = {},
    onNavigateToDeviceControl: () -> Unit = {},
    onNavigateToContacts: () -> Unit = {},
    onNavigateToSmsAssistance: () -> Unit = {},
    onNavigateToNotifications: () -> Unit = {},
    onNavigateToMemoryManagement: () -> Unit = {},
    onNavigateToTasks: () -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    DisposableEffect(context) {
        viewModel.attachContext(context)
        onDispose { }
    }

    // Request RECORD_AUDIO (+ POST_NOTIFICATIONS on Android 13+) when enabling Always-On Listening
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        viewModel.refreshPermissions(context)
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

        if (micGranted) {
            viewModel.setWakeWordEnabled(true)
        } else {
            viewModel.onWakeWordPermissionDenied()
        }
    }

    val reminderNotificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { viewModel.refreshPermissions(context) }

    fun requestEnableWakeWord() {
        val micGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        if (micGranted && notifGranted) {
            viewModel.setWakeWordEnabled(true)
        } else {
            val perms = buildList {
                if (!micGranted) add(Manifest.permission.RECORD_AUDIO)
                if (!notifGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
            }.toTypedArray()
            permissionLauncher.launch(perms)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = SpaceBlack,
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = "ASSISTANT SETTINGS",
                        color = TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = EveIcons.ArrowBack,
                            contentDescription = "Back",
                            tint = TextPrimary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = SpaceBlack
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(BackgroundGradient)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("PERSONAL MEMORY VAULT", color = TextTertiary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
            NavigationLinkCard(
                icon = EveIcons.Star,
                title = "Personal Memory Vault",
                subtitle = "${uiState.memories.size} encrypted local memories • Categories, search & export",
                onClick = onNavigateToMemoryManagement
            )

            Text("BACKEND CONNECTION", color = TextTertiary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = uiState.backendUrl, onValueChange = viewModel::updateBackendUrl,
                        modifier = Modifier.fillMaxWidth(), label = { Text("Backend URL") }, singleLine = true)
                    OutlinedTextField(value = uiState.backendKey, onValueChange = viewModel::updateBackendKey,
                        modifier = Modifier.fillMaxWidth(), label = { Text("Personal backend key") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation())
                    Text("USB: http://127.0.0.1:3000 (run adb reverse tcp:3000 tcp:3000). Wi-Fi: use the laptop's private LAN IP. Production requires HTTPS.", color = TextSecondary, fontSize = 11.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(uiState.backendStatus, color = if (uiState.backendStatus == "Connected") StateSuccess else TextSecondary, fontSize = 12.sp)
                        Button(onClick = viewModel::checkBackend) { Text("Save & check") }
                    }
                    Text("The personal access key is encrypted with Android Keystore on this device.", color = TextTertiary, fontSize = 10.sp)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !uiState.isNotificationPermissionGranted) {
                        OutlinedButton(onClick = { reminderNotificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                            Text("Enable reminder notifications")
                        }
                    }
                }
            }

            // Section 1: Sub-category Links
            Text(
                text = "SPECIALIZED CONFIGURATION",
                color = TextTertiary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.0.sp
            )

            NavigationLinkCard(
                icon = EveIcons.RecordVoiceOver,
                title = "Voice Profile & Synthesis",
                subtitle = "Tuning for ${uiState.selectedVoice.displayName}, speech rate and pitch",
                onClick = onNavigateToVoiceSettings
            )

            NavigationLinkCard(
                icon = EveIcons.Security,
                title = "Privacy & Permissions",
                subtitle = "Microphone access, telemetry, and on-device data",
                onClick = onNavigateToPrivacy
            )

            NavigationLinkCard(
                icon = EveIcons.Speed,
                title = "Zero-Cost AI Usage",
                subtitle = "Provider latency, token totals, and ₹0/month verification",
                onClick = onNavigateToUsage
            )

            NavigationLinkCard(
                icon = EveIcons.Phone,
                title = "Call Management & Dialer",
                subtitle = "Default phone dialer, contacts, recent calls, and voice calling",
                onClick = onNavigateToCallManagement
            )

            NavigationLinkCard(
                icon = EveIcons.Settings,
                title = "Device Control & Hardware",
                subtitle = "Flashlight, Media/Ring/Alarm volumes, storage & system panels",
                onClick = onNavigateToDeviceControl
            )

            NavigationLinkCard(
                icon = EveIcons.Contacts,
                title = "Contacts Directory",
                subtitle = "Search contacts, resolve duplicates, call or start SMS drafts",
                onClick = onNavigateToContacts
            )

            NavigationLinkCard(
                icon = EveIcons.RecordVoiceOver,
                title = "SMS Assistance",
                subtitle = "Resolve contact numbers, edit drafts, and open Messages safely",
                onClick = onNavigateToSmsAssistance
            )

            NavigationLinkCard(
                icon = EveIcons.Notifications,
                title = "Notification Assistant",
                subtitle = "Opt-in local notification reading, app filters & summaries",
                onClick = onNavigateToNotifications
            )

            NavigationLinkCard(
                icon = EveIcons.Speed,
                title = "Task Orchestration Dashboard",
                subtitle = "Multi-step plans, pending confirmations, failed steps & history",
                onClick = onNavigateToTasks
            )

            Spacer(modifier = Modifier.height(4.dp))

            // Section 2: Always-On Listening (Phase 4)
            Text(
                text = "ALWAYS-ON LISTENING",
                color = TextTertiary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.0.sp
            )

            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val isWakeWordUnavailable = uiState.wakeWordState == WakeWordState.UNAVAILABLE
                    SettingToggleRow(
                        icon = EveIcons.Mic,
                        title = "Wake Phrase \"Hey Eve\"",
                        description = if (isWakeWordUnavailable) {
                            "Unavailable on this build — tap Mic on Home for manual voice input"
                        } else {
                            "On-device listening while backgrounded or screen locked"
                        },
                        checked = uiState.isWakeWordEnabled,
                        enabled = !isWakeWordUnavailable,
                        onCheckedChange = { enabled ->
                            if (enabled) {
                                requestEnableWakeWord()
                            } else {
                                viewModel.setWakeWordEnabled(false)
                            }
                        }
                    )

                    val (statusText, statusColor) = when (uiState.wakeWordState) {
                        WakeWordState.IDLE        -> "Disabled" to TextTertiary
                        WakeWordState.STARTING    -> "Starting…" to ElectricCyan
                        WakeWordState.LISTENING   -> "Listening for \"Hey Eve\"" to StateSuccess
                        WakeWordState.DETECTED    -> "Wake word detected!" to ElectricCyan
                        WakeWordState.PAUSED      -> "Paused (mic in use)" to TextSecondary
                        WakeWordState.ERROR       -> "Error" to StateError
                        WakeWordState.UNAVAILABLE -> "Unavailable (Use Manual Mic)" to StateError
                    }

                    DiagnosticRow(
                        label = "Service Status",
                        value = statusText,
                        valueColor = statusColor
                    )
                    DiagnosticRow(
                        label = "Microphone Permission",
                        value = if (uiState.isMicPermissionGranted) "Granted" else "Not Granted",
                        valueColor = if (uiState.isMicPermissionGranted) StateSuccess else StateError
                    )
                    DiagnosticRow(label = "Wake Phrase", value = "\"Hey Eve\"")
                    DiagnosticRow(label = "Engine", value = "On-device sherpa-onnx (₹0/mo)")

                    uiState.wakeWordError?.let { err ->
                        Text(
                            text = "⚠ $err",
                            color = StateError,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    }

                    Text(
                        text = "Privacy: Wake word inference runs strictly on-device. No audio is sent to Groq, Gemini, OpenRouter, or cloud services during idle listening.",
                        color = TextTertiary,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )

                    if (uiState.wakeWordState != WakeWordState.IDLE &&
                        uiState.wakeWordState != WakeWordState.ERROR &&
                        uiState.wakeWordState != WakeWordState.UNAVAILABLE
                    ) {
                        Button(
                            onClick = { viewModel.setWakeWordEnabled(false) },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0x22DC2626),
                                contentColor = StateError
                            ),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, StateError.copy(alpha = 0.5f))
                        ) {
                            Text(
                                text = "Stop Always-On Listening",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    if (uiState.wakeWordState == WakeWordState.UNAVAILABLE) {
                        OutlinedButton(
                            onClick = { viewModel.recheckWakeWordAvailability() },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, StateError.copy(alpha = 0.5f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = StateError)
                        ) {
                            Text(
                                text = "Re-check Wake-Word Model Assets",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            val batteryIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            runCatching { context.startActivity(batteryIntent) }
                                .onFailure {
                                    val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                        data = android.net.Uri.fromParts("package", context.packageName, null)
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    runCatching { context.startActivity(fallback) }
                                }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.4f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ElectricCyan)
                    ) {
                        Text(
                            text = "Battery Optimization Settings (Set Unrestricted)",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            // Section 3: General Assistant Toggles
            Text(
                text = "INTERACTION CONTROLS",
                color = TextTertiary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.0.sp
            )

            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    SettingToggleRow(
                        icon = EveIcons.Vibration,
                        title = "Haptic Response",
                        description = "Vibrate subtly on state transitions",
                        checked = uiState.isHapticFeedbackEnabled,
                        onCheckedChange = { viewModel.setHapticFeedbackEnabled(it) }
                    )

                    SettingToggleRow(
                        icon = EveIcons.RecordVoiceOver,
                        title = "Continuous Conversation",
                        description = "Keep listening after speech completion",
                        checked = uiState.isContinuousListeningEnabled,
                        onCheckedChange = { viewModel.setContinuousListeningEnabled(it) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            // Section 4: Diagnostic Telemetry Card
            Text(
                text = "SYSTEM ARCHITECTURE",
                color = TextTertiary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.0.sp
            )

            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(imageVector = EveIcons.Info, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(18.dp))
                        Text(text = "EVE Engine Telemetry", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    DiagnosticRow(label = "Platform", value = "Android (API 24+)")
                    DiagnosticRow(label = "Architecture", value = uiState.architecture)
                    DiagnosticRow(label = "Backend Engine", value = "Node.js + Express + TS")
                    DiagnosticRow(label = "Client Version", value = uiState.appVersion)
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun NavigationLinkCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(ElectricCyan.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = ElectricCyan,
                    modifier = Modifier.size(22.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }

            Icon(
                imageVector = EveIcons.ChevronRight,
                contentDescription = null,
                tint = TextTertiary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun SettingToggleRow(
    icon: ImageVector,
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (checked) ElectricCyan else TextTertiary,
            modifier = Modifier.size(22.dp)
        )

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (enabled) TextPrimary else TextSecondary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = description,
                color = TextSecondary,
                fontSize = 12.sp
            )
        }

        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = SpaceBlack,
                checkedTrackColor = ElectricCyan,
                uncheckedThumbColor = TextTertiary,
                uncheckedTrackColor = GlassSurface
            )
        )
    }
}

@Composable
private fun DiagnosticRow(
    label: String,
    value: String,
    valueColor: Color = TextSecondary
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = TextTertiary, fontSize = 12.sp)
        Text(text = value, color = valueColor, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

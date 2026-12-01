package com.eve.assistant.ui.device

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.eve.assistant.tools.SettingsTarget
import com.eve.assistant.ui.components.EveIcons
import com.eve.assistant.ui.components.GlassCard
import com.eve.assistant.ui.theme.BackgroundGradient
import com.eve.assistant.ui.theme.CyberViolet
import com.eve.assistant.ui.theme.ElectricCyan
import com.eve.assistant.ui.theme.GlassSurface
import com.eve.assistant.ui.theme.SpaceBlack
import com.eve.assistant.ui.theme.StateError
import com.eve.assistant.ui.theme.StateSuccess
import com.eve.assistant.ui.theme.TextPrimary
import com.eve.assistant.ui.theme.TextSecondary
import com.eve.assistant.ui.theme.TextTertiary
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceControlScreen(
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: DeviceControlViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.refresh()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = SpaceBlack,
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = "DEVICE CONTROL",
                        color = TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(EveIcons.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refresh() }) {
                        Icon(EveIcons.Refresh, contentDescription = "Refresh", tint = ElectricCyan)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SpaceBlack)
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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (uiState.isLoading) {
                Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = ElectricCyan)
                }
            }

            uiState.errorMessage?.let { err ->
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = Color(0x33DC2626)
                ) {
                    Text(
                        text = err,
                        color = StateError,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            uiState.statusMessage?.let { msg ->
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = msg,
                        color = StateSuccess,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            // 1. Flashlight Hardware Toggle
            Text("HARDWARE TORCH", color = TextTertiary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Camera Flashlight", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = if (uiState.hasFlashlight) "Controls rear camera torch via CameraManager" else "Torch hardware not available",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = uiState.isFlashlightOn,
                        enabled = uiState.hasFlashlight,
                        onCheckedChange = { viewModel.toggleFlashlight(it) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = SpaceBlack,
                            checkedTrackColor = ElectricCyan,
                            uncheckedThumbColor = TextTertiary,
                            uncheckedTrackColor = GlassSurface
                        )
                    )
                }
            }

            // 2. Volume Streams
            Text("AUDIO STREAM VOLUMES", color = TextTertiary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (uiState.volumes.isEmpty()) {
                        Text("Audio stream telemetry unavailable.", color = TextSecondary, fontSize = 12.sp)
                    } else {
                        uiState.volumes.forEach { vol ->
                            Column {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(
                                        text = if (vol.isDndRestricted) "${vol.stream.displayName} (DND Restricted)" else vol.stream.displayName,
                                        color = TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text("${vol.percent}%", color = ElectricCyan, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                }
                                Slider(
                                    value = vol.percent.toFloat(),
                                    onValueChange = { viewModel.setVolume(vol.stream, it.roundToInt()) },
                                    valueRange = 0f..100f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = ElectricCyan,
                                        activeTrackColor = ElectricCyan,
                                        inactiveTrackColor = GlassSurface
                                    )
                                )
                            }
                        }
                    }
                }
            }

            // 3. System Settings & Connectivity Panels (Honest intent handoffs)
            Text("SYSTEM PANELS & SETTINGS", color = TextTertiary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsRowPair(
                        leftLabel = "Internet Panel",
                        onLeft = { viewModel.openSettings(SettingsTarget.WIFI_PANEL) },
                        rightLabel = "Bluetooth",
                        onRight = { viewModel.openSettings(SettingsTarget.BLUETOOTH) }
                    )
                    SettingsRowPair(
                        leftLabel = "Display",
                        onLeft = { viewModel.openSettings(SettingsTarget.DISPLAY) },
                        rightLabel = "Brightness Info",
                        onRight = { viewModel.openSettings(SettingsTarget.BRIGHTNESS) }
                    )
                    SettingsRowPair(
                        leftLabel = "Sound",
                        onLeft = { viewModel.openSettings(SettingsTarget.SOUND) },
                        rightLabel = "Vibration",
                        onRight = { viewModel.openSettings(SettingsTarget.VIBRATION) }
                    )
                    SettingsRowPair(
                        leftLabel = "Do Not Disturb",
                        onLeft = { viewModel.openSettings(SettingsTarget.DND) },
                        rightLabel = "Location",
                        onRight = { viewModel.openSettings(SettingsTarget.LOCATION) }
                    )
                }
            }

            // 4. Device Telemetry
            Text("DEVICE TELEMETRY & STORAGE", color = TextTertiary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    InfoRow("Device Model", uiState.deviceModel)
                    InfoRow("OS Version", uiState.androidVersion)
                    InfoRow(
                        "Battery",
                        uiState.batteryPercent?.let {
                            "$it% (${if (uiState.isCharging) "Charging" else "Discharging"}${if (uiState.isPowerSaveMode == true) ", Saver On" else ""})"
                        } ?: "Unavailable"
                    )
                    InfoRow("Connectivity", uiState.connectivityLabel)
                    uiState.wifiEnabled?.let { InfoRow("Wi-Fi Radio", if (it) "Enabled" else "Disabled") }
                    InfoRow("Available Storage", "${uiState.storageFreeLabel} / ${uiState.storageTotalLabel}")
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SettingsRowPair(
    leftLabel: String,
    onLeft: () -> Unit,
    rightLabel: String,
    onRight: () -> Unit
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsChipButton(leftLabel, Modifier.weight(1f), onLeft)
        SettingsChipButton(rightLabel, Modifier.weight(1f), onRight)
    }
}

@Composable
private fun SettingsChipButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(CyberViolet.copy(alpha = 0.16f))
            .clickable(onClick = onClick)
            .padding(vertical = 11.dp, horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = ElectricCyan, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = TextTertiary, fontSize = 12.sp)
        Text(value, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

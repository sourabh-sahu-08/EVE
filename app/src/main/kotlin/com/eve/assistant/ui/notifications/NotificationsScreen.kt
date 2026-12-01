package com.eve.assistant.ui.notifications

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.eve.assistant.ui.components.EveIcons
import com.eve.assistant.ui.components.GlassCard
import com.eve.assistant.ui.theme.BackgroundGradient
import com.eve.assistant.ui.theme.CyberViolet
import com.eve.assistant.ui.theme.ElectricCyan
import com.eve.assistant.ui.theme.GlassBorder
import com.eve.assistant.ui.theme.GlassSurface
import com.eve.assistant.ui.theme.NeonAmber
import com.eve.assistant.ui.theme.SpaceBlack
import com.eve.assistant.ui.theme.StateSuccess
import com.eve.assistant.ui.theme.TextPrimary
import com.eve.assistant.ui.theme.TextSecondary
import com.eve.assistant.ui.theme.TextTertiary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationsScreen(
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: NotificationsViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.refreshAccessStatus()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = SpaceBlack,
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = "NOTIFICATION ASSISTANT",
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
                    IconButton(onClick = { viewModel.refreshAccessStatus() }) {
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
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Onboarding / Access Status Card
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Read Permitted Notifications", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = "Disabled by default. Never stored permanently or uploaded to cloud AI.",
                                color = TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                        Switch(
                            checked = uiState.filterPrefs.isEnabledByUser,
                            onCheckedChange = { viewModel.setAssistantEnabled(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = SpaceBlack,
                                checkedTrackColor = ElectricCyan,
                                uncheckedThumbColor = TextTertiary,
                                uncheckedTrackColor = GlassSurface
                            )
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (uiState.hasSystemAccess) {
                                if (uiState.isServiceConnected) "Android Access: Granted & Connected"
                                else "Android Access: Granted (Awaiting bind)"
                            } else {
                                "Android Access: Not Granted"
                            },
                            color = if (uiState.hasSystemAccess) StateSuccess else NeonAmber,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        OutlinedButton(onClick = { viewModel.openSystemNotificationAccessSettings() }) {
                            Text(if (uiState.hasSystemAccess) "Manage" else "Grant Access", fontSize = 11.sp, color = ElectricCyan)
                        }
                    }
                }
            }

            // 2. Category Ignore Filters
            Text("IGNORED CATEGORIES", color = TextTertiary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("service", "sys", "progress", "transport", "promo").forEach { cat ->
                    val ignored = cat in uiState.filterPrefs.ignoredCategories
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (ignored) CyberViolet.copy(alpha = 0.28f) else GlassSurface)
                            .border(1.dp, if (ignored) CyberViolet else GlassBorder, RoundedCornerShape(8.dp))
                            .clickable { viewModel.toggleIgnoreCategory(cat) }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(cat.replaceFirstChar { it.uppercase() }, color = if (ignored) ElectricCyan else TextSecondary, fontSize = 10.sp)
                    }
                }
            }

            // 3. Actions Row
            if (uiState.filterPrefs.isEnabledByUser && uiState.hasSystemAccess) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { viewModel.summarizeSelectedOrAll() },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = ElectricCyan, contentColor = SpaceBlack)
                    ) {
                        Text("Summarize Locally", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = { viewModel.clearActiveCache() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Clear List", fontSize = 12.sp, color = TextPrimary)
                    }
                }
            }

            uiState.summaryText?.let { summary ->
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Text(summary, color = ElectricCyan, fontSize = 12.sp, modifier = Modifier.padding(12.dp))
                }
            }

            uiState.statusMessage?.let { msg ->
                Text(msg, color = StateSuccess, fontSize = 11.sp)
            }

            // 4. Active Permitted Notifications List
            if (!uiState.hasSystemAccess || !uiState.filterPrefs.isEnabledByUser) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (!uiState.hasSystemAccess) "Grant Android Notification Access above to view notifications."
                        else "Enable Notification Reading above to inspect permitted notifications.",
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                }
            } else if (uiState.notifications.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("No active permitted notifications.", color = TextSecondary, fontSize = 13.sp)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(uiState.notifications, key = { it.key }) { item ->
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Text("${item.appLabel} • ${item.category}", color = ElectricCyan, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            text = "Read",
                                            color = StateSuccess,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.clickable { viewModel.readNotificationAloud(item) }
                                        )
                                        Text(
                                            text = "Mute App",
                                            color = NeonAmber,
                                            fontSize = 11.sp,
                                            modifier = Modifier.clickable { viewModel.toggleIgnorePackage(item.packageName) }
                                        )
                                    }
                                }
                                if (item.title.isNotBlank()) {
                                    Text(item.title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                }
                                if (item.text.isNotBlank()) {
                                    Text(item.text, color = TextSecondary, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

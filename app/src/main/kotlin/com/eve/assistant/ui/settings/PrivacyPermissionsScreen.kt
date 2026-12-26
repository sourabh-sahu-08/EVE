package com.eve.assistant.ui.settings

import android.Manifest
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.telecom.TelecomManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eve.assistant.notifications.EveNotificationListenerService
import com.eve.assistant.ui.components.EveIcons
import com.eve.assistant.ui.components.GlassCard
import com.eve.assistant.ui.theme.BackgroundGradient
import com.eve.assistant.ui.theme.ElectricCyan
import com.eve.assistant.ui.theme.SpaceBlack
import com.eve.assistant.ui.theme.StateError
import com.eve.assistant.ui.theme.StateSuccess
import com.eve.assistant.ui.theme.TextPrimary
import com.eve.assistant.ui.theme.TextSecondary
import com.eve.assistant.ui.theme.TextTertiary

/**
 * Displays real-time Android runtime permissions, roles, special access statuses,
 * user-controlled settings launchers, local data export, and full reset.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacyPermissionsScreen(
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showConfirmResetDialog by remember { mutableStateOf(false) }
    var showConfirmExportDialog by remember { mutableStateOf(false) }
    var exportFeedback by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }

    DisposableEffect(context) {
        viewModel.attachContext(context)
        onDispose { }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshPermissions(context)
        refreshTick++
    }

    val activityResultLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshPermissions(context)
        refreshTick++
    }

    fun isGranted(perm: String) = ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

    val statusSnapshot = remember(refreshTick, uiState) {
        val mic = isGranted(Manifest.permission.RECORD_AUDIO)
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) isGranted(Manifest.permission.POST_NOTIFICATIONS) else true
        val contacts = isGranted(Manifest.permission.READ_CONTACTS)
        val callPhone = isGranted(Manifest.permission.CALL_PHONE)
        val callLog = isGranted(Manifest.permission.READ_CALL_LOG)
        val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
        val isDialer = tm?.defaultDialerPackage == context.packageName
        val notifListener = runCatching { EveNotificationListenerService.isNotificationAccessGranted(context) }.getOrDefault(false)
        val fullScreenAllowed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.canUseFullScreenIntent() == true
        } else {
            true
        }
        listOf(mic, notif, contacts, callPhone, callLog, isDialer, notifListener, fullScreenAllowed)
    }

    fun openAppDetailsSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
        runCatching { activityResultLauncher.launch(intent) }
    }

    fun requestDefaultDialer() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = context.getSystemService(RoleManager::class.java)
            if (rm.isRoleAvailable(RoleManager.ROLE_DIALER)) {
                activityResultLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_DIALER))
            }
        } else {
            val intent = Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER).apply {
                putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, context.packageName)
            }
            runCatching { activityResultLauncher.launch(intent) }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = SpaceBlack,
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = "PRIVACY & PERMISSIONS",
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
                    IconButton(onClick = {
                        viewModel.refreshPermissions(context)
                        refreshTick++
                    }) {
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
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "SYSTEM PERMISSIONS & ROLES",
                color = TextTertiary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.0.sp
            )

            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    PermissionStatusRow(
                        icon = EveIcons.Mic,
                        title = "Microphone Access",
                        description = "Required for voice queries & on-device wake word",
                        isGranted = statusSnapshot[0],
                        actionLabel = if (statusSnapshot[0]) "Settings" else "Grant",
                        onAction = {
                            if (statusSnapshot[0]) openAppDetailsSettings()
                            else permLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    )

                    PermissionStatusRow(
                        icon = EveIcons.Notifications,
                        title = "Push Notifications",
                        description = "Displays reminder alerts and active call/listening state",
                        isGranted = statusSnapshot[1],
                        actionLabel = if (statusSnapshot[1]) "Settings" else "Grant",
                        onAction = {
                            if (!statusSnapshot[1] && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                openAppDetailsSettings()
                            }
                        }
                    )

                    PermissionStatusRow(
                        icon = EveIcons.Contacts,
                        title = "Contacts Access",
                        description = "Resolves names locally for Calls and SMS drafts (never uploaded)",
                        isGranted = statusSnapshot[2],
                        actionLabel = if (statusSnapshot[2]) "Settings" else "Grant",
                        onAction = {
                            if (statusSnapshot[2]) openAppDetailsSettings()
                            else permLauncher.launch(Manifest.permission.READ_CONTACTS)
                        }
                    )

                    PermissionStatusRow(
                        icon = EveIcons.Phone,
                        title = "Phone Calling",
                        description = "Places outgoing calls after explicit user confirmation",
                        isGranted = statusSnapshot[3],
                        actionLabel = if (statusSnapshot[3]) "Settings" else "Grant",
                        onAction = {
                            if (statusSnapshot[3]) openAppDetailsSettings()
                            else permLauncher.launch(Manifest.permission.CALL_PHONE)
                        }
                    )

                    PermissionStatusRow(
                        icon = EveIcons.History,
                        title = "Call History",
                        description = "Supports local redial, missed-call count, and recent caller queries",
                        isGranted = statusSnapshot[4],
                        actionLabel = if (statusSnapshot[4]) "Settings" else "Grant",
                        onAction = {
                            if (statusSnapshot[4]) openAppDetailsSettings()
                            else permLauncher.launch(Manifest.permission.READ_CALL_LOG)
                        }
                    )

                    PermissionStatusRow(
                        icon = EveIcons.Dialpad,
                        title = "Default Dialer Role",
                        description = "Enables InCallService answer, reject, mute, speaker & CallStyle UI",
                        isGranted = statusSnapshot[5],
                        actionLabel = if (statusSnapshot[5]) "Active" else "Enable",
                        onAction = { if (!statusSnapshot[5]) requestDefaultDialer() }
                    )

                    PermissionStatusRow(
                        icon = EveIcons.Security,
                        title = "Notification Access",
                        description = "Opt-in listener for reading/summarizing active notifications locally",
                        isGranted = statusSnapshot[6],
                        actionLabel = "Configure",
                        onAction = {
                            runCatching {
                                activityResultLauncher.launch(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            }
                        }
                    )

                    PermissionStatusRow(
                        icon = EveIcons.Info,
                        title = "Full-Screen Call Alerts",
                        description = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            "Allows incoming CallStyle notifications to display over lock screen"
                        } else {
                            "Supported automatically on this Android version when dialer is active"
                        },
                        isGranted = statusSnapshot[7],
                        actionLabel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) "Manage" else "OK",
                        onAction = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                val intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
                                    data = Uri.fromParts("package", context.packageName, null)
                                }
                                runCatching { activityResultLauncher.launch(intent) }
                                    .onFailure { openAppDetailsSettings() }
                            }
                        }
                    )
                }
            }

            OutlinedButton(
                onClick = { openAppDetailsSettings() },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text("Open System App Permissions Page", color = ElectricCyan, fontWeight = FontWeight.Medium)
            }

            Text(
                text = "DATA HANDLING POLICIES",
                color = TextTertiary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.0.sp
            )

            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    PrivacyBulletRow(
                        title = "Strict Local Boundaries",
                        detail = "Contacts, Call Logs, Notifications, Reminders, Notes, and Semantic Memories stay strictly on-device. Contacts and notifications are never uploaded in bulk to cloud AI."
                    )
                    PrivacyBulletRow(
                        title = "Local Wake Word Inference",
                        detail = "\"Hey Eve\" detection runs 100% on-device via sherpa-onnx. No background audio streams to cloud AI while idle."
                    )
                }
            }

            Text(
                text = "DATA RETENTION & RESET",
                color = TextTertiary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.0.sp
            )

            OutlinedButton(
                onClick = { showConfirmExportDialog = true },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.5f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = ElectricCyan)
            ) {
                Text(text = "Export All Local Data to Clipboard", fontWeight = FontWeight.SemiBold)
            }

            Button(
                onClick = { showConfirmResetDialog = true },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0x22DC2626),
                    contentColor = StateError
                ),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, StateError.copy(alpha = 0.5f))
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(vertical = 4.dp)
                ) {
                    Icon(imageVector = EveIcons.DeleteForever, contentDescription = null, tint = StateError)
                    Text(text = "Reset All Preferences & Local Data", fontWeight = FontWeight.SemiBold)
                }
            }

            (exportFeedback ?: uiState.privacyStatusMessage)?.let { msg ->
                Text(
                    text = msg,
                    color = StateSuccess,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }

            if (showConfirmExportDialog) {
                AlertDialog(
                    onDismissRequest = { showConfirmExportDialog = false },
                    title = { Text("Export unencrypted plaintext data?") },
                    text = {
                        Text(
                            "Exported data (memories, notes, reminders, and history) is placed on the system clipboard as unencrypted plaintext and is controlled by you."
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                showConfirmExportDialog = false
                                val exported = viewModel.exportAllLocalData()
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("EVE Local Data Export", exported))
                                exportFeedback = "Copied plaintext local memories, notes, reminders, and history to clipboard."
                            }
                        ) {
                            Text("Copy Plaintext")
                        }
                    },
                    dismissButton = {
                        OutlinedButton(onClick = { showConfirmExportDialog = false }) {
                            Text("Cancel")
                        }
                    }
                )
            }

            if (showConfirmResetDialog) {
                AlertDialog(
                    onDismissRequest = { showConfirmResetDialog = false },
                    title = { Text("Reset all local data & preferences?") },
                    text = {
                        Text(
                            "This permanently deletes conversation history, saved memories, local notes, scheduled reminders, notification filters, backend connection keys, and voice settings from this device."
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                showConfirmResetDialog = false
                                exportFeedback = null
                                viewModel.resetToDefaults()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = StateError)
                        ) {
                            Text("Reset All")
                        }
                    },
                    dismissButton = {
                        OutlinedButton(onClick = { showConfirmResetDialog = false }) {
                            Text("Cancel")
                        }
                    }
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun PermissionStatusRow(
    icon: ImageVector,
    title: String,
    description: String,
    isGranted: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(if (isGranted) StateSuccess.copy(alpha = 0.15f) else StateError.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isGranted) StateSuccess else StateError,
                modifier = Modifier.size(20.dp)
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = description, color = TextSecondary, fontSize = 11.sp, lineHeight = 14.sp)
        }

        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = if (isGranted) "Active" else "Denied",
                color = if (isGranted) StateSuccess else StateError,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = actionLabel,
                color = ElectricCyan,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable(onClick = onAction)
            )
        }
    }
}

@Composable
private fun PrivacyBulletRow(title: String, detail: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text = title, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Text(text = detail, color = TextSecondary, fontSize = 12.sp, lineHeight = 16.sp)
    }
}

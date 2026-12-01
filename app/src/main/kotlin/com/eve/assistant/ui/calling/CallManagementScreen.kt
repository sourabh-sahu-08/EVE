package com.eve.assistant.ui.calling

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.os.Build
import android.telecom.TelecomManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.eve.assistant.calling.DialerActivity
import com.eve.assistant.calling.DialpadGrid
import com.eve.assistant.calling.model.ActiveCallState
import com.eve.assistant.calling.model.CallLogEntry
import com.eve.assistant.calling.model.CallStateEnum
import com.eve.assistant.calling.model.CallType
import com.eve.assistant.calling.model.ContactEntry
import com.eve.assistant.ui.components.EveIcons
import com.eve.assistant.ui.components.GlassCard
import com.eve.assistant.ui.theme.ElectricCyan
import com.eve.assistant.ui.theme.EmeraldLight
import com.eve.assistant.ui.theme.NeonAmber
import com.eve.assistant.ui.theme.NeonRed
import com.eve.assistant.ui.theme.SpaceBlack
import com.eve.assistant.ui.theme.SpaceBlackLight
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CallManagementScreen(
    onNavigateBack: () -> Unit,
    viewModel: CallViewModel = viewModel()
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()

    // Permissions launcher
    val permissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshState()
    }

    // Role launcher for Default Dialer
    val roleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshState()
    }

    fun requestRole() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            if (roleManager.isRoleAvailable(RoleManager.ROLE_DIALER)) {
                roleLauncher.launch(roleManager.createRequestRoleIntent(RoleManager.ROLE_DIALER))
            }
        } else {
            val intent = Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER).apply {
                putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, context.packageName)
            }
            roleLauncher.launch(intent)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.refreshState()
    }

    val backgroundGradient = Brush.verticalGradient(
        colors = listOf(SpaceBlack, SpaceBlackLight)
    )

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color.Transparent
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(backgroundGradient)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 16.dp)
            ) {
                // Top App Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onNavigateBack) {
                            Icon(EveIcons.ArrowBack, contentDescription = "Back", tint = Color.White)
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Call Management",
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    // Quick redial button
                    ElevatedButton(
                        onClick = { viewModel.redial() },
                        colors = ButtonDefaults.elevatedButtonColors(
                            containerColor = ElectricCyan.copy(alpha = 0.2f),
                            contentColor = ElectricCyan
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(text = "Redial", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

                // Status & Role Card
                GlassCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Default Phone App",
                                color = Color.White.copy(alpha = 0.7f),
                                fontSize = 13.sp
                            )

                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (uiState.isDefaultDialer) EmeraldLight.copy(alpha = 0.2f)
                                        else NeonAmber.copy(alpha = 0.2f)
                                    )
                                    .clickable { if (!uiState.isDefaultDialer) requestRole() }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(if (uiState.isDefaultDialer) EmeraldLight else NeonAmber)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (uiState.isDefaultDialer) "Enabled" else "Set as Default",
                                    color = if (uiState.isDefaultDialer) EmeraldLight else NeonAmber,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }

                        // Permissions summary & request action
                        if (!uiState.hasCallPermission || !uiState.hasContactsPermission || !uiState.hasCallLogPermission) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Permissions missing: ${
                                        listOfNotNull(
                                            if (!uiState.hasCallPermission) "Call" else null,
                                            if (!uiState.hasContactsPermission) "Contacts" else null,
                                            if (!uiState.hasCallLogPermission) "Logs" else null
                                        ).joinToString(", ")
                                    }",
                                    color = NeonAmber,
                                    fontSize = 12.sp
                                )

                                ElevatedButton(
                                    onClick = {
                                        permissionsLauncher.launch(
                                            arrayOf(
                                                Manifest.permission.CALL_PHONE,
                                                Manifest.permission.READ_CONTACTS,
                                                Manifest.permission.READ_CALL_LOG
                                            )
                                        )
                                    },
                                    colors = ButtonDefaults.elevatedButtonColors(
                                        containerColor = NeonAmber.copy(alpha = 0.2f),
                                        contentColor = NeonAmber
                                    ),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text("Grant", fontSize = 11.sp)
                                }
                            }
                        }

                        if (uiState.statusMessage != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = uiState.statusMessage!!,
                                color = ElectricCyan,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }

                // Active Call or Terminal Error Banner
                AnimatedVisibility(visible = uiState.activeCallState.isCallActive || uiState.activeCallState.isTerminalError) {
                    ActiveCallView(
                        state = uiState.activeCallState,
                        onAnswer = { viewModel.answerCall() },
                        onReject = { viewModel.rejectCall() },
                        onHangUp = { viewModel.hangUp() },
                        onToggleMute = { viewModel.toggleMute() },
                        onToggleSpeaker = { viewModel.toggleSpeaker() }
                    )
                }

                // Tabs: Recents, Keypad, Contacts (Material3 SecondaryTabRow - zero deprecation)
                SecondaryTabRow(
                    selectedTabIndex = uiState.selectedTabIndex,
                    containerColor = Color.Transparent,
                    contentColor = ElectricCyan,
                    indicator = {
                        TabRowDefaults.SecondaryIndicator(
                            modifier = Modifier.tabIndicatorOffset(uiState.selectedTabIndex, matchContentSize = false),
                            color = ElectricCyan
                        )
                    }
                ) {
                    Tab(
                        selected = uiState.selectedTabIndex == 0,
                        onClick = { viewModel.setTabIndex(0) },
                        text = { Text("Recents", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                    )
                    Tab(
                        selected = uiState.selectedTabIndex == 1,
                        onClick = { viewModel.setTabIndex(1) },
                        text = { Text("Keypad", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                    )
                    Tab(
                        selected = uiState.selectedTabIndex == 2,
                        onClick = { viewModel.setTabIndex(2) },
                        text = { Text("Contacts", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Tab Content
                when (uiState.selectedTabIndex) {
                    0 -> RecentsTabContent(
                        calls = uiState.recentCalls,
                        selectedFilter = uiState.selectedRecentsFilter,
                        isLoading = uiState.isLoadingData,
                        hasPermission = uiState.hasCallLogPermission,
                        onFilterSelect = { viewModel.setRecentsFilter(it) },
                        onCall = { number, name -> viewModel.placeCall(number, name) }
                    )
                    1 -> KeypadTabContent(
                        dialInput = uiState.dialInput,
                        onDigit = { viewModel.onDialDigit(it) },
                        onBackspace = { viewModel.onDialBackspace() },
                        onCall = { viewModel.placeCall(uiState.dialInput) }
                    )
                    2 -> ContactsTabContent(
                        contacts = uiState.searchResults,
                        searchQuery = uiState.searchQuery,
                        isLoading = uiState.isLoadingData,
                        hasPermission = uiState.hasContactsPermission,
                        onQueryChange = { viewModel.onSearchQueryChanged(it) },
                        onCall = { number, name -> viewModel.placeCall(number, name) }
                    )
                }
            }
        }
    }
}

@Composable
fun ActiveCallView(
    state: ActiveCallState,
    onAnswer: () -> Unit,
    onReject: () -> Unit,
    onHangUp: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit
) {
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = state.remoteDisplayName.ifBlank { state.remoteNumber.ifBlank { "Active Call" } },
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )

            val status = when (state.callState) {
                CallStateEnum.RINGING -> "INCOMING CALL"
                CallStateEnum.DIALING -> "DIALING..."
                CallStateEnum.CONNECTING -> "CONNECTING..."
                CallStateEnum.ACTIVE -> "CONNECTED: %02d:%02d".format(state.durationSeconds / 60, state.durationSeconds % 60)
                CallStateEnum.HOLDING -> "ON HOLD"
                CallStateEnum.REJECTED -> state.errorMessage ?: "CALL REJECTED"
                CallStateEnum.FAILED -> state.errorMessage ?: "CALL FAILED"
                else -> "CALL ENDING"
            }

            Text(
                text = status,
                color = when (state.callState) {
                    CallStateEnum.ACTIVE -> EmeraldLight
                    CallStateEnum.REJECTED, CallStateEnum.FAILED -> NeonRed
                    else -> ElectricCyan
                },
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium
            )

            Spacer(modifier = Modifier.height(12.dp))

            if (state.isTerminalError) {
                // Terminal error state: no controls active
            } else if (state.isIncomingRinging) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    ElevatedButton(
                        onClick = onReject,
                        colors = ButtonDefaults.elevatedButtonColors(containerColor = NeonRed),
                        shape = CircleShape,
                        modifier = Modifier.size(50.dp)
                    ) {
                        Icon(EveIcons.CallEnd, contentDescription = "Decline", tint = Color.White)
                    }

                    ElevatedButton(
                        onClick = onAnswer,
                        colors = ButtonDefaults.elevatedButtonColors(containerColor = EmeraldLight),
                        shape = CircleShape,
                        modifier = Modifier.size(50.dp)
                    ) {
                        Icon(EveIcons.Phone, contentDescription = "Answer", tint = Color.White)
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (state.supportsInCallControls) {
                        IconButton(
                            onClick = onToggleMute,
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(if (state.isMuted) NeonAmber.copy(alpha = 0.3f) else Color.White.copy(alpha = 0.1f))
                        ) {
                            Icon(
                                if (state.isMuted) EveIcons.MicOff else EveIcons.Mic,
                                contentDescription = "Mute",
                                tint = if (state.isMuted) NeonAmber else Color.White
                            )
                        }
                    }

                    ElevatedButton(
                        onClick = onHangUp,
                        colors = ButtonDefaults.elevatedButtonColors(containerColor = NeonRed),
                        shape = CircleShape,
                        modifier = Modifier.size(54.dp)
                    ) {
                        Icon(EveIcons.CallEnd, contentDescription = "Hang Up", tint = Color.White)
                    }

                    if (state.supportsInCallControls) {
                        IconButton(
                            onClick = onToggleSpeaker,
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(if (state.isSpeakerOn) ElectricCyan.copy(alpha = 0.3f) else Color.White.copy(alpha = 0.1f))
                        ) {
                            Icon(
                                if (state.isSpeakerOn) EveIcons.VolumeUp else EveIcons.VolumeOff,
                                contentDescription = "Speaker",
                                tint = if (state.isSpeakerOn) ElectricCyan else Color.White
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RecentsTabContent(
    calls: List<CallLogEntry>,
    selectedFilter: RecentsFilter = RecentsFilter.ALL,
    isLoading: Boolean = false,
    hasPermission: Boolean,
    onFilterSelect: (RecentsFilter) -> Unit = {},
    onCall: (String, String?) -> Unit
) {
    if (!hasPermission) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = "Call Log permission required to display history.",
                color = Color.White.copy(alpha = 0.5f),
                fontSize = 13.sp
            )
        }
        return
    }

    if (isLoading && calls.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = ElectricCyan)
        }
        return
    }

    val filteredCalls = when (selectedFilter) {
        RecentsFilter.ALL -> calls
        RecentsFilter.MISSED -> calls.filter { it.type == CallType.MISSED }
        RecentsFilter.OUTGOING -> calls.filter { it.type == CallType.OUTGOING }
        RecentsFilter.INCOMING -> calls.filter { it.type == CallType.INCOMING }
    }

    val dateFormat = remember { SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault()) }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            RecentsFilter.entries.forEach { filter ->
                val active = selectedFilter == filter
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) ElectricCyan.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f))
                        .clickable { onFilterSelect(filter) }
                        .padding(vertical = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = filter.label,
                        color = if (active) ElectricCyan else Color.White.copy(alpha = 0.65f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        if (filteredCalls.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "No ${if (selectedFilter == RecentsFilter.ALL) "recent" else selectedFilter.label.lowercase()} calls found.",
                    color = Color.White.copy(alpha = 0.5f),
                    fontSize = 13.sp
                )
            }
            return
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(filteredCalls) { entry ->
            GlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onCall(entry.number, entry.cachedName) }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = entry.cachedName ?: entry.number,
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val typeLabel = when (entry.type) {
                                CallType.INCOMING -> "Incoming"
                                CallType.OUTGOING -> "Outgoing"
                                CallType.MISSED -> "Missed"
                                CallType.REJECTED -> "Rejected"
                                CallType.BLOCKED -> "Blocked"
                                CallType.UNKNOWN -> "Call"
                            }
                            val typeColor = when (entry.type) {
                                CallType.MISSED, CallType.REJECTED -> NeonRed
                                CallType.OUTGOING -> ElectricCyan
                                CallType.INCOMING -> EmeraldLight
                                else -> Color.White.copy(alpha = 0.5f)
                            }
                            Text(
                                text = "$typeLabel • ${dateFormat.format(Date(entry.timestampMillis))}",
                                color = typeColor,
                                fontSize = 11.sp
                            )
                        }
                    }

                    IconButton(
                        onClick = { onCall(entry.number, entry.cachedName) },
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(EmeraldLight.copy(alpha = 0.15f))
                    ) {
                        Icon(EveIcons.Phone, contentDescription = "Call", tint = EmeraldLight, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        }
    }
}

@Composable
fun KeypadTabContent(
    dialInput: String,
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
    onCall: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Display
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = dialInput.ifEmpty { "Enter Number" },
                color = if (dialInput.isEmpty()) Color.White.copy(alpha = 0.3f) else Color.White,
                fontSize = if (dialInput.length > 14) 24.sp else 32.sp,
                fontWeight = FontWeight.Light,
                fontFamily = FontFamily.Monospace,
                maxLines = 1
            )
        }

        // Keypad Grid
        DialpadGrid(
            onDigit = onDigit,
            onBackspace = onBackspace,
            onCall = onCall
        )
    }
}

@Composable
fun ContactsTabContent(
    contacts: List<ContactEntry>,
    searchQuery: String,
    isLoading: Boolean = false,
    hasPermission: Boolean,
    onQueryChange: (String) -> Unit,
    onCall: (String, String?) -> Unit
) {
    if (!hasPermission) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = "Contacts permission required to display address book.",
                color = Color.White.copy(alpha = 0.5f),
                fontSize = 13.sp
            )
        }
        return
    }

    if (isLoading && contacts.isEmpty() && searchQuery.isBlank()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = ElectricCyan)
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onQueryChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp),
            placeholder = { Text("Search contacts by name...", color = Color.White.copy(alpha = 0.4f)) },
            leadingIcon = { Icon(EveIcons.Search, contentDescription = "Search", tint = ElectricCyan) },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = ElectricCyan,
                unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White
            ),
            shape = RoundedCornerShape(12.dp)
        )

        if (contacts.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = if (searchQuery.isNotBlank()) "No contacts matching \"$searchQuery\"" else "No contacts loaded.",
                    color = Color.White.copy(alpha = 0.5f),
                    fontSize = 13.sp
                )
            }
            return
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(contacts) { contact ->
                GlassCard(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                    ) {
                        Text(
                            text = contact.displayName,
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        contact.numbers.forEach { num ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onCall(num.number, contact.displayName) }
                                    .padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(
                                        text = num.number,
                                        color = Color.White.copy(alpha = 0.9f),
                                        fontSize = 13.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                    Text(
                                        text = num.typeLabel,
                                        color = ElectricCyan,
                                        fontSize = 11.sp
                                    )
                                }

                                IconButton(
                                    onClick = { onCall(num.number, contact.displayName) },
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(EmeraldLight.copy(alpha = 0.15f))
                                ) {
                                    Icon(EveIcons.Phone, contentDescription = "Call", tint = EmeraldLight, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

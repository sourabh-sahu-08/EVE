package com.eve.assistant.ui.sms

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.eve.assistant.ui.components.EveIcons
import com.eve.assistant.ui.components.GlassCard
import com.eve.assistant.ui.theme.BackgroundGradient
import com.eve.assistant.ui.theme.ElectricCyan
import com.eve.assistant.ui.theme.NeonAmber
import com.eve.assistant.ui.theme.SpaceBlack
import com.eve.assistant.ui.theme.StateError
import com.eve.assistant.ui.theme.StateSuccess
import com.eve.assistant.ui.theme.TextPrimary
import com.eve.assistant.ui.theme.TextSecondary
import com.eve.assistant.ui.theme.TextTertiary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmsAssistanceScreen(
    onNavigateBack: () -> Unit,
    prefillContactName: String = "",
    prefillPhoneNumber: String = "",
    modifier: Modifier = Modifier,
    viewModel: SmsAssistanceViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showConfirmDialog by remember { mutableStateOf(false) }

    val contactsPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { viewModel.refreshPermissions() }

    LaunchedEffect(prefillContactName, prefillPhoneNumber) {
        viewModel.refreshPermissions()
        if (prefillContactName.isNotBlank() || prefillPhoneNumber.isNotBlank()) {
            viewModel.prefill(prefillContactName, prefillPhoneNumber)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = SpaceBlack,
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = "SMS ASSISTANCE",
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
            if (!uiState.hasContactsPermission) {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Contacts Permission Optional", color = NeonAmber, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Enter a phone number manually below, or grant READ_CONTACTS to resolve contacts by name.",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                        OutlinedButton(onClick = { contactsPermLauncher.launch(Manifest.permission.READ_CONTACTS) }) {
                            Text("Grant Contacts Permission", fontSize = 12.sp, color = ElectricCyan)
                        }
                    }
                }
            }

            Text("RECIPIENT", color = TextTertiary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
            OutlinedTextField(
                value = uiState.recipientQuery,
                onValueChange = viewModel::onRecipientQueryChanged,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Search contact name or enter phone number") },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ElectricCyan,
                    unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary
                )
            )

            if (uiState.matchingContacts.isNotEmpty()) {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Select exact contact & number:", color = ElectricCyan, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        uiState.matchingContacts.take(6).forEach { contact ->
                            contact.numbers.forEach { num ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { viewModel.selectNumber(contact.displayName, num.number) }
                                        .padding(vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("${contact.displayName} (${num.typeLabel})", color = TextPrimary, fontSize = 13.sp)
                                    Text(num.number, color = ElectricCyan, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                }
            }

            if (uiState.selectedPhoneNumber.isNotBlank()) {
                Text(
                    text = "Selected target: ${uiState.selectedRecipientName.ifBlank { "Direct Number" }} • ${uiState.selectedPhoneNumber}",
                    color = StateSuccess,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            Text("MESSAGE PREVIEW", color = TextTertiary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
            OutlinedTextField(
                value = uiState.messageBody,
                onValueChange = viewModel::onMessageBodyChanged,
                modifier = Modifier.fillMaxWidth().height(140.dp),
                label = { Text("Edit SMS message before opening Messages app") },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ElectricCyan,
                    unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary
                )
            )

            Text(
                text = "Security: EVE prepares SMS drafts locally using ACTION_SENDTO and never sends messages silently.",
                color = TextTertiary,
                fontSize = 11.sp
            )

            uiState.errorMessage?.let { Text(it, color = StateError, fontSize = 12.sp) }
            uiState.statusMessage?.let { Text(it, color = StateSuccess, fontSize = 12.sp) }

            Button(
                onClick = { showConfirmDialog = true },
                enabled = uiState.selectedPhoneNumber.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = ElectricCyan, contentColor = SpaceBlack),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text("Review & Open in Messages App", fontWeight = FontWeight.Bold)
            }

            if (showConfirmDialog) {
                AlertDialog(
                    onDismissRequest = { showConfirmDialog = false },
                    title = { Text("Open SMS draft in Messages?") },
                    text = {
                        Text(
                            "Recipient: ${uiState.selectedRecipientName.ifBlank { uiState.selectedPhoneNumber }} (${uiState.selectedPhoneNumber})\n\n" +
                                "Message: ${uiState.messageBody.ifBlank { "(Empty draft)" }}"
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                showConfirmDialog = false
                                viewModel.openInMessagesApp()
                            }
                        ) {
                            Text("Open Messages")
                        }
                    },
                    dismissButton = {
                        OutlinedButton(onClick = { showConfirmDialog = false }) {
                            Text("Cancel")
                        }
                    }
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

package com.eve.assistant.ui.memory

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.eve.assistant.data.local.MemoryCategory
import com.eve.assistant.data.local.SemanticMemory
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class ExpirationPreset(val label: String, val durationMs: Long?) {
    KEEP("Keep current", null),
    NONE("No expiration", null),
    SEVEN_DAYS("7 days", 7L * 24L * 60L * 60L * 1000L),
    THIRTY_DAYS("30 days", 30L * 24L * 60L * 60L * 1000L),
    NINETY_DAYS("90 days", 90L * 24L * 60L * 60L * 1000L)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryManagementScreen(
    onNavigateBack: () -> Unit,
    viewModel: MemoryViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    var showEditorDialog by remember { mutableStateOf(false) }
    var editingMemory by remember { mutableStateOf<SemanticMemory?>(null) }
    var pendingDeleteMemory by remember { mutableStateOf<SemanticMemory?>(null) }
    var showClearAllConfirm by remember { mutableStateOf(false) }
    var pendingPlaintextExportMode by remember { mutableStateOf<String?>(null) }

    val exportFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                val content = withContext(Dispatchers.IO) { viewModel.buildExportText() }
                val writeResult = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { stream ->
                            stream.write(content.toByteArray(Charsets.UTF_8))
                        } ?: error("Unable to open output file")
                    }
                }
                writeResult.fold(
                    onSuccess = {
                        Toast.makeText(context, "Memories exported to selected file.", Toast.LENGTH_SHORT).show()
                    },
                    onFailure = { err ->
                        Toast.makeText(context, "Export failed: ${err.message}", Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }
    }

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
                            text = "Personal Memory Vault",
                            color = TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold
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
                    actions = {
                        IconButton(onClick = viewModel::refresh) {
                            Icon(
                                imageVector = EveIcons.Refresh,
                                contentDescription = "Refresh memories",
                                tint = ElectricCyan
                            )
                        }
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                        containerColor = Color.Transparent
                    )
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
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = EveIcons.Security,
                                        contentDescription = null,
                                        tint = if (uiState.hasKeyError) StateError else StateSuccess,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "${uiState.allMemories.size} Stored Memories",
                                        color = TextPrimary,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = (if (uiState.hasKeyError) StateError else StateSuccess).copy(alpha = 0.14f)
                                ) {
                                    Text(
                                        text = if (uiState.hasKeyError) "Keystore Issue" else "AES-256 Local",
                                        color = if (uiState.hasKeyError) StateError else StateSuccess,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            Text(
                                text = "Memories are stored encrypted on this device with Android Keystore AES-256-GCM. Passwords, API keys, tokens, and card numbers are automatically blocked.",
                                color = TextSecondary,
                                fontSize = 12.sp
                            )

                            if (uiState.hasKeyError) {
                                Text(
                                    text = "Warning: Some stored records could not be decrypted with the current Keystore key. You can delete affected entries or clear all to reinitialize clean storage.",
                                    color = StateError,
                                    fontSize = 12.sp
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Include relevant memories in AI requests",
                                        color = TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = if (uiState.allowCloudSharing) {
                                            "Enabled: EVE asks explicit per-request consent showing which specific memories you choose to share."
                                        } else {
                                            "Off by default: memories stay strictly local on-device."
                                        },
                                        color = TextTertiary,
                                        fontSize = 11.sp
                                    )
                                }
                                Switch(
                                    checked = uiState.allowCloudSharing,
                                    onCheckedChange = viewModel::setAllowCloudSharing,
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = SpaceBlack,
                                        checkedTrackColor = ElectricCyan,
                                        uncheckedThumbColor = TextSecondary,
                                        uncheckedTrackColor = GlassSurface
                                    )
                                )
                            }
                        }
                    }
                }

                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    editingMemory = null
                                    showEditorDialog = true
                                },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ElectricCyan,
                                    contentColor = SpaceBlack
                                )
                            ) {
                                Text("Add Memory", fontWeight = FontWeight.SemiBold)
                            }
                            OutlinedButton(
                                onClick = {
                                    pendingPlaintextExportMode = "file"
                                },
                                enabled = uiState.allMemories.isNotEmpty(),
                                border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.5f))
                            ) {
                                Text("Export File", color = ElectricCyan)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    pendingPlaintextExportMode = "clipboard"
                                },
                                enabled = uiState.allMemories.isNotEmpty(),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Copy Export", color = TextPrimary)
                            }
                            OutlinedButton(
                                onClick = { showClearAllConfirm = true },
                                enabled = uiState.allMemories.isNotEmpty(),
                                modifier = Modifier.weight(1f),
                                border = BorderStroke(1.dp, StateError.copy(alpha = 0.6f))
                            ) {
                                Text("Clear All", color = StateError)
                            }
                        }
                    }
                }

                uiState.statusMessage?.let { status ->
                    item {
                        StatusBanner(
                            message = status,
                            isError = false,
                            onDismiss = viewModel::clearMessages
                        )
                    }
                }

                uiState.errorMessage?.let { error ->
                    item {
                        StatusBanner(
                            message = error,
                            isError = true,
                            onDismiss = viewModel::clearMessages
                        )
                    }
                }

                item {
                    OutlinedTextField(
                        value = uiState.searchQuery,
                        onValueChange = viewModel::setSearchQuery,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        leadingIcon = {
                            Icon(
                                imageVector = EveIcons.Search,
                                contentDescription = null,
                                tint = TextSecondary
                            )
                        },
                        label = { Text("Search personal memories") }
                    )
                }

                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = uiState.selectedCategory == null,
                            onClick = { viewModel.setCategoryFilter(null) },
                            label = { Text("All (${uiState.allMemories.size})") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ElectricCyan.copy(alpha = 0.22f),
                                selectedLabelColor = ElectricCyan,
                                labelColor = TextSecondary
                            )
                        )
                        MemoryCategory.entries.forEach { category ->
                            val count = uiState.allMemories.count { it.category == category }
                            FilterChip(
                                selected = uiState.selectedCategory == category,
                                onClick = { viewModel.setCategoryFilter(category) },
                                label = { Text("${category.displayName} ($count)") },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = ElectricCyan.copy(alpha = 0.22f),
                                    selectedLabelColor = ElectricCyan,
                                    labelColor = TextSecondary
                                )
                            )
                        }
                    }
                }

                if (uiState.filteredMemories.isEmpty()) {
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = EveIcons.Info,
                                    contentDescription = null,
                                    tint = ElectricCyan
                                )
                                Text(
                                    text = if (uiState.allMemories.isEmpty()) {
                                        "No saved memories yet. Say \"Remember that...\" or tap Add Memory."
                                    } else {
                                        "No memories match this search or category filter."
                                    },
                                    color = TextSecondary,
                                    fontSize = 13.sp
                                )
                            }
                        }
                    }
                } else {
                    items(uiState.filteredMemories, key = { it.id }) { memory ->
                        MemoryCardItem(
                            memory = memory,
                            onClick = { viewModel.selectMemory(memory) },
                            onEdit = {
                                editingMemory = memory
                                showEditorDialog = true
                            },
                            onDelete = { pendingDeleteMemory = memory }
                        )
                    }
                }
            }
        }
    }

    pendingPlaintextExportMode?.let { mode ->
        AlertDialog(
            onDismissRequest = { pendingPlaintextExportMode = null },
            title = { Text("Export unencrypted plaintext?") },
            text = {
                Text(
                    "Exported text files and clipboard copies are NOT encrypted by Android Keystore. Once exported, the file or clipboard content is controlled by you—only share or save it in a trusted location."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingPlaintextExportMode = null
                        if (mode == "file") {
                            exportFileLauncher.launch("eve-memories.txt")
                        } else {
                            val text = viewModel.buildExportText()
                            if (text.isNotBlank()) {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("EVE personal memories", text))
                                Toast.makeText(context, "Plaintext memories copied to clipboard.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                ) {
                    Text(if (mode == "file") "Choose File" else "Copy Plaintext")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingPlaintextExportMode = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showEditorDialog) {
        MemoryEditorDialog(
            initialMemory = editingMemory,
            onDismiss = {
                showEditorDialog = false
                editingMemory = null
            },
            onSave = { content, category, importance, preset ->
                val now = System.currentTimeMillis()
                val existing = editingMemory
                if (existing == null) {
                    val expiresAt = preset.durationMs?.let { now + it }
                    viewModel.addMemory(
                        text = content,
                        category = category,
                        importanceScore = importance,
                        expiresAtEpochMs = expiresAt
                    )
                } else {
                    val (expiresAt, clearExp) = when (preset) {
                        ExpirationPreset.KEEP -> existing.expiresAtEpochMs to false
                        ExpirationPreset.NONE -> null to true
                        else -> preset.durationMs?.let { now + it } to false
                    }
                    viewModel.updateMemory(
                        id = existing.id,
                        text = content,
                        category = category,
                        importanceScore = importance,
                        expiresAtEpochMs = expiresAt,
                        clearExpiration = clearExp
                    )
                }
                showEditorDialog = false
                editingMemory = null
            }
        )
    }

    uiState.selectedMemory?.let { selected ->
        MemoryDetailDialog(
            memory = selected,
            onDismiss = { viewModel.selectMemory(null) },
            onEdit = {
                viewModel.selectMemory(null)
                editingMemory = selected
                showEditorDialog = true
            },
            onDelete = {
                viewModel.selectMemory(null)
                pendingDeleteMemory = selected
            }
        )
    }

    pendingDeleteMemory?.let { toDelete ->
        AlertDialog(
            onDismissRequest = { pendingDeleteMemory = null },
            title = { Text("Delete this memory?") },
            text = { Text("Remove \"${toDelete.text}\" from EVE's encrypted local vault?") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteMemory(toDelete.id)
                        pendingDeleteMemory = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = StateError)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteMemory = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showClearAllConfirm) {
        AlertDialog(
            onDismissRequest = { showClearAllConfirm = false },
            title = { Text("Clear all personal memories?") },
            text = {
                Text("This permanently deletes all ${uiState.allMemories.size} saved facts from encrypted local storage.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.clearAllMemories()
                        showClearAllConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = StateError)
                ) {
                    Text("Clear All")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun StatusBanner(
    message: String,
    isError: Boolean,
    onDismiss: () -> Unit
) {
    val accent = if (isError) StateError else StateSuccess
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onDismiss),
        shape = RoundedCornerShape(12.dp),
        color = accent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (isError) EveIcons.ErrorOutline else EveIcons.CheckCircle,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = message,
                color = TextPrimary,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "Dismiss",
                color = accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun MemoryCardItem(
    memory: SemanticMemory,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = ElectricCyan.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = memory.category.displayName,
                        color = ElectricCyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = EveIcons.Star,
                        contentDescription = null,
                        tint = ElectricCyan,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Importance ${memory.importanceScore}/5",
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                }
            }

            Text(
                text = memory.text,
                color = TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )

            Text(
                text = "Updated ${formatEpoch(memory.updatedAtEpochMs)}" +
                    (memory.expiresAtEpochMs?.let { " • Expires ${formatEpoch(it)}" } ?: ""),
                color = TextTertiary,
                fontSize = 11.sp
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onEdit) {
                    Text("Edit", color = ElectricCyan, fontSize = 12.sp)
                }
                TextButton(onClick = onDelete) {
                    Text("Delete", color = StateError, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun MemoryEditorDialog(
    initialMemory: SemanticMemory?,
    onDismiss: () -> Unit,
    onSave: (String, MemoryCategory, Int, ExpirationPreset) -> Unit
) {
    var content by remember(initialMemory) { mutableStateOf(initialMemory?.text.orEmpty()) }
    var category by remember(initialMemory) {
        mutableStateOf(initialMemory?.category ?: MemoryCategory.GENERAL)
    }
    var importance by remember(initialMemory) {
        mutableIntStateOf(initialMemory?.importanceScore ?: 3)
    }
    var expirationPreset by remember(initialMemory) {
        mutableStateOf(
            if (initialMemory?.expiresAtEpochMs != null) ExpirationPreset.KEEP else ExpirationPreset.NONE
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (initialMemory == null) "Add Personal Memory" else "Edit Memory")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    label = { Text("What should EVE remember?") }
                )

                Text("Category", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    MemoryCategory.entries.forEach { cat ->
                        FilterChip(
                            selected = category == cat,
                            onClick = { category = cat },
                            label = { Text(cat.displayName, fontSize = 11.sp) }
                        )
                    }
                }

                Text("Importance Score ($importance/5)", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (1..5).forEach { score ->
                        FilterChip(
                            selected = importance == score,
                            onClick = { importance = score },
                            label = { Text("$score") }
                        )
                    }
                }

                Text("Expiration", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val options = if (initialMemory?.expiresAtEpochMs != null) {
                        ExpirationPreset.entries
                    } else {
                        ExpirationPreset.entries.filter { it != ExpirationPreset.KEEP }
                    }
                    options.forEach { preset ->
                        FilterChip(
                            selected = expirationPreset == preset,
                            onClick = { expirationPreset = preset },
                            label = { Text(preset.label, fontSize = 11.sp) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(content, category, importance, expirationPreset) },
                enabled = content.isNotBlank()
            ) {
                Text(if (initialMemory == null) "Save" else "Update")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun MemoryDetailDialog(
    memory: SemanticMemory,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(memory.category.displayName) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(memory.text, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(4.dp))
                Text("Importance: ${memory.importanceScore}/5", fontSize = 12.sp, color = TextSecondary)
                Text("User approved: ${if (memory.isUserApproved) "Yes" else "No"}", fontSize = 12.sp, color = TextSecondary)
                Text("Created: ${formatEpoch(memory.createdAtEpochMs)}", fontSize = 12.sp, color = TextSecondary)
                Text("Updated: ${formatEpoch(memory.updatedAtEpochMs)}", fontSize = 12.sp, color = TextSecondary)
                Text("Last accessed: ${formatEpoch(memory.lastAccessedEpochMs)}", fontSize = 12.sp, color = TextSecondary)
                Text(
                    "Expires: ${memory.expiresAtEpochMs?.let(::formatEpoch) ?: "Never"}",
                    fontSize = 12.sp,
                    color = TextSecondary
                )
                memory.sourceConversationRef?.takeIf { it.isNotBlank() }?.let { src ->
                    Text("Source: $src", fontSize = 12.sp, color = TextSecondary)
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onDelete) {
                    Text("Delete", color = StateError)
                }
                Button(onClick = onEdit) {
                    Text("Edit")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

private fun formatEpoch(epochMs: Long): String {
    return SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()).format(Date(epochMs))
}

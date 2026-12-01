package com.eve.assistant.ui.memory

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.eve.assistant.data.local.AssistantPreferencesManager
import com.eve.assistant.data.local.AssistantPreferencesStore
import com.eve.assistant.data.local.MemoryCategory
import com.eve.assistant.data.local.SemanticMemory
import com.eve.assistant.data.local.SemanticMemoryStore
import com.eve.assistant.data.local.SensitiveMemoryGuard
import com.eve.assistant.data.local.SharedPreferencesSemanticMemoryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class MemoryUiState(
    val allMemories: List<SemanticMemory> = emptyList(),
    val filteredMemories: List<SemanticMemory> = emptyList(),
    val selectedCategory: MemoryCategory? = null,
    val searchQuery: String = "",
    val selectedMemory: SemanticMemory? = null,
    val isLoading: Boolean = true,
    val hasKeyError: Boolean = false,
    val allowCloudSharing: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

/**
 * ViewModel managing EVE's encrypted personal memory vault, category filtering,
 * search, manual add/edit/delete/clear, SAF export formatting, and cloud-isolation opt-in.
 */
class MemoryViewModel @JvmOverloads constructor(
    application: Application,
    private val storeOverride: SemanticMemoryStore? = null,
    private val prefsStoreOverride: AssistantPreferencesStore? = null
) : AndroidViewModel(application) {

    private val memoryStore: SemanticMemoryStore by lazy {
        storeOverride ?: SharedPreferencesSemanticMemoryStore(getApplication())
    }
    private val prefsStore: AssistantPreferencesStore by lazy {
        prefsStoreOverride ?: AssistantPreferencesManager.get(getApplication())
    }

    private val _uiState = MutableStateFlow(MemoryUiState())
    val uiState: StateFlow<MemoryUiState> = _uiState.asStateFlow()

    private var refreshJob: Job? = null

    init {
        prefsStore.preferences
            .onEach { prefs ->
                _uiState.update { it.copy(allowCloudSharing = prefs.allowCloudMemorySharing) }
            }
            .launchIn(viewModelScope)
        refresh()
    }

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val items = memoryStore.all()
                    val keyError = memoryStore.hasKeyError()
                    items to keyError
                }
            }
            result.fold(
                onSuccess = { (items, keyError) ->
                    _uiState.update { current ->
                        current.copy(
                            allMemories = items,
                            filteredMemories = applyFilters(items, current.selectedCategory, current.searchQuery),
                            isLoading = false,
                            hasKeyError = keyError
                        )
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            hasKeyError = true,
                            errorMessage = error.message ?: "Unable to read local memory store."
                        )
                    }
                }
            )
        }
    }

    fun setCategoryFilter(category: MemoryCategory?) {
        _uiState.update { current ->
            current.copy(
                selectedCategory = category,
                filteredMemories = applyFilters(current.allMemories, category, current.searchQuery)
            )
        }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { current ->
            current.copy(
                searchQuery = query,
                filteredMemories = applyFilters(current.allMemories, current.selectedCategory, query)
            )
        }
    }

    fun selectMemory(memory: SemanticMemory?) {
        _uiState.update { it.copy(selectedMemory = memory) }
    }

    fun addMemory(
        text: String,
        category: MemoryCategory,
        importanceScore: Int,
        expiresAtEpochMs: Long?
    ) {
        val cleaned = text.trim()
        if (cleaned.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Memory content cannot be empty.") }
            return
        }
        if (SensitiveMemoryGuard.isSensitive(cleaned)) {
            _uiState.update {
                it.copy(
                    errorMessage = "For your security, passwords, API keys, tokens, and card/account numbers are never stored in memory."
                )
            }
            return
        }

        viewModelScope.launch {
            val saveResult = withContext(Dispatchers.IO) {
                runCatching {
                    memoryStore.saveStructured(
                        text = cleaned,
                        category = category,
                        importanceScore = importanceScore.coerceIn(1, 5),
                        expiresAtEpochMs = expiresAtEpochMs,
                        sourceConversationRef = "manual_vault",
                        isUserApproved = true
                    )
                    memoryStore.all() to memoryStore.hasKeyError()
                }
            }
            saveResult.fold(
                onSuccess = { (items, keyError) ->
                    _uiState.update { current ->
                        current.copy(
                            allMemories = items,
                            filteredMemories = applyFilters(items, current.selectedCategory, current.searchQuery),
                            hasKeyError = keyError,
                            statusMessage = "Saved memory locally.",
                            errorMessage = null
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(errorMessage = err.message ?: "Failed to save memory.") }
                }
            )
        }
    }

    fun updateMemory(
        id: String,
        text: String,
        category: MemoryCategory,
        importanceScore: Int,
        expiresAtEpochMs: Long?,
        clearExpiration: Boolean
    ) {
        val cleaned = text.trim()
        if (cleaned.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Memory content cannot be empty.") }
            return
        }
        if (SensitiveMemoryGuard.isSensitive(cleaned)) {
            _uiState.update {
                it.copy(
                    errorMessage = "For your security, passwords, API keys, tokens, and card/account numbers are never stored in memory."
                )
            }
            return
        }

        viewModelScope.launch {
            val updateResult = withContext(Dispatchers.IO) {
                runCatching {
                    val updated = memoryStore.updateStructured(
                        id = id,
                        text = cleaned,
                        category = category,
                        importanceScore = importanceScore.coerceIn(1, 5),
                        expiresAtEpochMs = expiresAtEpochMs,
                        clearExpiration = clearExpiration
                    )
                    Triple(updated, memoryStore.all(), memoryStore.hasKeyError())
                }
            }
            updateResult.fold(
                onSuccess = { (updated, items, keyError) ->
                    _uiState.update { current ->
                        val refreshedSelected = current.selectedMemory?.id?.let { selId ->
                            items.firstOrNull { it.id == selId }
                        }
                        current.copy(
                            allMemories = items,
                            filteredMemories = applyFilters(items, current.selectedCategory, current.searchQuery),
                            selectedMemory = refreshedSelected,
                            hasKeyError = keyError,
                            statusMessage = if (updated) "Memory updated." else null,
                            errorMessage = if (updated) null else "Memory item no longer exists."
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(errorMessage = err.message ?: "Failed to update memory.") }
                }
            )
        }
    }

    fun deleteMemory(id: String) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    memoryStore.delete(id)
                    memoryStore.all() to memoryStore.hasKeyError()
                }
            }
            result.fold(
                onSuccess = { (items, keyError) ->
                    _uiState.update { current ->
                        current.copy(
                            allMemories = items,
                            filteredMemories = applyFilters(items, current.selectedCategory, current.searchQuery),
                            selectedMemory = if (current.selectedMemory?.id == id) null else current.selectedMemory,
                            hasKeyError = keyError,
                            statusMessage = "Memory deleted.",
                            errorMessage = null
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(errorMessage = err.message ?: "Failed to delete memory.") }
                }
            )
        }
    }

    fun clearAllMemories() {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    memoryStore.clear()
                    memoryStore.all() to memoryStore.hasKeyError()
                }
            }
            result.fold(
                onSuccess = { (items, keyError) ->
                    _uiState.update { current ->
                        current.copy(
                            allMemories = items,
                            filteredMemories = applyFilters(items, current.selectedCategory, current.searchQuery),
                            selectedMemory = null,
                            hasKeyError = keyError,
                            statusMessage = "All personal memories cleared.",
                            errorMessage = null
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(errorMessage = err.message ?: "Failed to clear memories.") }
                }
            )
        }
    }

    fun setAllowCloudSharing(enabled: Boolean) {
        prefsStore.update { it.copy(allowCloudMemorySharing = enabled) }
        _uiState.update {
            it.copy(
                allowCloudSharing = enabled,
                statusMessage = if (enabled) {
                    "Approved memories may be shared selectively with cloud AI."
                } else {
                    "Cloud memory sharing disabled. Memories stay local only."
                }
            )
        }
    }

    fun buildExportText(): String = memoryStore.exportText()

    fun clearMessages() {
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    private fun applyFilters(
        items: List<SemanticMemory>,
        category: MemoryCategory?,
        query: String
    ): List<SemanticMemory> {
        val byCategory = if (category == null) items else items.filter { it.category == category }
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return byCategory
        return byCategory.filter {
            it.text.contains(trimmed, ignoreCase = true) ||
                it.category.displayName.contains(trimmed, ignoreCase = true)
        }
    }
}

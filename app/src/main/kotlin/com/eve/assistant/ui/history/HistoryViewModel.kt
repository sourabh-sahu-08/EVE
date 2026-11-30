package com.eve.assistant.ui.history

import android.content.Context
import androidx.lifecycle.ViewModel
import com.eve.assistant.data.local.ConversationMemoryStore
import com.eve.assistant.data.local.InMemoryConversationMemoryStore
import com.eve.assistant.data.local.SharedPreferencesConversationMemoryStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Calendar

/**
 * ViewModel managing persisted conversation history timeline and search/filter state.
 */
class HistoryViewModel(
    private var memoryStore: ConversationMemoryStore = InMemoryConversationMemoryStore()
) : ViewModel() {

    private val _uiState = MutableStateFlow(HistoryUiState())
    val uiState: StateFlow<HistoryUiState> = _uiState.asStateFlow()

    private var contextAttached = false

    init {
        reloadFromStore()
    }

    fun attachContext(context: Context) {
        if (!contextAttached && memoryStore is InMemoryConversationMemoryStore) {
            memoryStore = SharedPreferencesConversationMemoryStore(context.applicationContext)
            contextAttached = true
        }
        reloadFromStore()
    }

    fun reloadFromStore() {
        val loaded = memoryStore.loadSessions()
        _uiState.update { current ->
            current.copy(
                sessions = loaded,
                filteredSessions = applyFilters(loaded, current.selectedFilter, current.searchQuery)
            )
        }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { current ->
            val updated = current.copy(searchQuery = query)
            updated.copy(filteredSessions = applyFilters(current.sessions, updated.selectedFilter, query))
        }
    }

    fun onFilterSelected(filter: HistoryFilter) {
        _uiState.update { current ->
            val updated = current.copy(selectedFilter = filter)
            updated.copy(filteredSessions = applyFilters(current.sessions, filter, current.searchQuery))
        }
    }

    fun toggleFavorite(sessionId: String) {
        val updatedSessions = memoryStore.toggleFavorite(sessionId)
        _uiState.update { current ->
            current.copy(
                sessions = updatedSessions,
                filteredSessions = applyFilters(updatedSessions, current.selectedFilter, current.searchQuery)
            )
        }
    }

    fun updateSession(session: HistorySession) {
        val updatedSessions = memoryStore.updateSession(session)
        _uiState.update { current ->
            current.copy(
                sessions = updatedSessions,
                filteredSessions = applyFilters(updatedSessions, current.selectedFilter, current.searchQuery)
            )
        }
    }

    fun deleteSession(sessionId: String) {
        val updatedSessions = memoryStore.deleteSession(sessionId)
        _uiState.update { current ->
            current.copy(
                sessions = updatedSessions,
                filteredSessions = applyFilters(updatedSessions, current.selectedFilter, current.searchQuery)
            )
        }
    }

    fun exportAsText(): String = memoryStore.exportAsText()

    fun clearHistory() {
        memoryStore.clearAll()
        _uiState.update {
            it.copy(
                sessions = emptyList(),
                filteredSessions = emptyList()
            )
        }
    }

    private fun applyFilters(
        sessions: List<HistorySession>,
        filter: HistoryFilter,
        query: String
    ): List<HistorySession> {
        return sessions
            .filter { session ->
                when (filter) {
                    HistoryFilter.ALL -> true
                    HistoryFilter.TODAY -> session.createdAtEpochMs > 0L &&
                        session.createdAtEpochMs in todayStartMillis()..System.currentTimeMillis()
                    HistoryFilter.FAVORITES -> session.isFavorite
                }
            }
            .filter { session ->
                if (query.isBlank()) true
                else session.userQuery.contains(query, ignoreCase = true) ||
                        session.eveResponse.contains(query, ignoreCase = true)
            }
    }

    private fun todayStartMillis(): Long = Calendar.getInstance().run {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        timeInMillis
    }
}

package com.eve.assistant.ui.usage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.eve.assistant.data.model.UsageResult
import com.eve.assistant.data.repository.AssistantRepository
import com.eve.assistant.data.repository.DefaultAssistantRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * ViewModel fetching real zero-cost AI usage totals and per-provider latency metrics
 * from the Phase 3 backend (/api/usage/summary and /api/usage/providers).
 */
class UsageViewModel(
    private val repository: AssistantRepository = DefaultAssistantRepository()
) : ViewModel() {

    private val _uiState = MutableStateFlow(UsageUiState())
    val uiState: StateFlow<UsageUiState> = _uiState.asStateFlow()

    private var fetchJob: Job? = null

    fun refresh() {
        fetchJob?.cancel()
        fetchJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            when (val res = repository.fetchUsageDashboard()) {
                is UsageResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            data = res.data,
                            errorMessage = null
                        )
                    }
                }
                is UsageResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = res.message
                        )
                    }
                }
            }
        }
    }
}

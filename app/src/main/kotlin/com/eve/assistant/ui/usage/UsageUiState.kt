package com.eve.assistant.ui.usage

import com.eve.assistant.data.model.UsageDashboardData

data class UsageUiState(
    val isLoading: Boolean = false,
    val data: UsageDashboardData? = null,
    val errorMessage: String? = null
)

package com.eve.assistant.data.model

data class ChatMessage(
    val role: String,
    val content: String
)

data class TokenUsage(
    val promptTokens: Int,
    val completionTokens: Int,
    val totalTokens: Int,
    val isEstimated: Boolean
)

data class FallbackStep(
    val provider: String,
    val model: String,
    val reason: String,
    val category: String,
    val durationMs: Long
)

data class StructuredAction(
    val type: String,
    val params: Map<String, String> = emptyMap(),
    val requiresConfirmation: Boolean = true,
    val clarificationQuestion: String? = null
)

data class InteractResponse(
    val text: String,
    val provider: String,
    val model: String,
    val latencyMs: Long,
    val fallbackCount: Int,
    val fallbackHistory: List<FallbackStep>,
    val tokens: TokenUsage,
    val action: StructuredAction? = null,
    val planSteps: List<StructuredAction> = emptyList(),
    val conversationSummary: String? = null
)

enum class AiErrorKind {
    BACKEND_CONNECTION_ERROR,
    HTTP_ERROR,
    PROVIDER_RATE_LIMIT,
    PROVIDER_AUTH_ERROR,
    ALL_PROVIDERS_EXHAUSTED,
    UNEXPECTED_RESPONSE
}

sealed interface AssistantResult {
    data class Success(val response: InteractResponse) : AssistantResult
    data class Error(
        val message: String,
        val fallbackHistory: List<FallbackStep> = emptyList(),
        val errorKind: AiErrorKind? = null,
        val httpStatusCode: Int? = null
    ) : AssistantResult
}

data class UsageTotals(
    val totalRequests: Int,
    val totalSuccesses: Int,
    val totalErrors: Int,
    val totalTokens: Int
)

data class UsageSummary(
    val status: String,
    val zeroCostModeEnabled: Boolean,
    val costTrackingAvailable: Boolean,
    val totals: UsageTotals,
    val recentRecordsCount: Int,
    val lastUpdated: String?
)

data class ProviderUsageStats(
    val provider: String,
    val requests: Int,
    val successes: Int,
    val errors: Int,
    val promptTokens: Int,
    val completionTokens: Int,
    val totalTokens: Int,
    val avgLatencyMs: Long,
    val rateLimitHits: Int
)

data class UsageDashboardData(
    val summary: UsageSummary,
    val providers: List<ProviderUsageStats>
)

sealed interface UsageResult {
    data class Success(val data: UsageDashboardData) : UsageResult
    data class Error(val message: String) : UsageResult
}

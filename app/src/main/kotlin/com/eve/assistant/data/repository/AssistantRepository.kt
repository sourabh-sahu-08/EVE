package com.eve.assistant.data.repository

import android.content.Context
import com.eve.assistant.data.api.AssistantApiClient
import com.eve.assistant.data.model.AssistantResult
import com.eve.assistant.data.model.ChatMessage
import com.eve.assistant.data.model.UsageResult

interface AssistantRepository {
    fun attachContext(context: Context) {}
    fun setServerUrl(url: String)
    fun getServerUrl(): String
    suspend fun interact(
        message: String,
        history: List<ChatMessage> = emptyList(),
        responseStyle: String = "concise",
        language: String = "auto",
        conversationSummary: String? = null
    ): AssistantResult
    suspend fun fetchUsageDashboard(): UsageResult
}

class DefaultAssistantRepository(
    private val apiClient: AssistantApiClient = AssistantApiClient()
) : AssistantRepository {

    override fun attachContext(context: Context) = apiClient.attachContext(context)

    override fun setServerUrl(url: String) {
        apiClient.setBaseUrl(url)
    }

    override fun getServerUrl(): String {
        return apiClient.getBaseUrl()
    }

    override suspend fun interact(
        message: String,
        history: List<ChatMessage>,
        responseStyle: String,
        language: String,
        conversationSummary: String?
    ): AssistantResult {
        return apiClient.interact(
            message = message,
            history = history,
            responseStyle = responseStyle,
            language = language,
            conversationSummary = conversationSummary
        )
    }

    override suspend fun fetchUsageDashboard(): UsageResult {
        return apiClient.fetchUsageDashboard()
    }
}

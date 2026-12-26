package com.eve.assistant.data.api

import android.content.Context
import com.eve.assistant.data.model.AiErrorKind
import com.eve.assistant.data.model.AssistantResult
import com.eve.assistant.data.model.ChatMessage
import com.eve.assistant.data.model.FallbackStep
import com.eve.assistant.data.model.InteractResponse
import com.eve.assistant.data.model.ProviderUsageStats
import com.eve.assistant.data.model.StructuredAction
import com.eve.assistant.data.model.TokenUsage
import com.eve.assistant.data.model.UsageDashboardData
import com.eve.assistant.data.model.UsageResult
import com.eve.assistant.data.model.UsageSummary
import com.eve.assistant.data.model.UsageTotals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedReader
import java.io.EOFException
import java.io.IOException
import java.io.InputStreamReader
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

class AssistantApiClient(
    private var baseUrl: String = "http://127.0.0.1:3000",
    private var apiKey: String = ""
) {
    private var settings: BackendConnectionSettings? = null

    fun attachContext(context: Context) {
        settings = BackendConnectionSettings(context).also { baseUrl = it.baseUrl; apiKey = it.apiKey }
    }

    fun setBaseUrl(url: String) {
        this.baseUrl = url.trimEnd('/')
    }

    fun getBaseUrl(): String = baseUrl
    fun setApiKey(key: String) { apiKey = key }

    suspend fun interact(
        message: String,
        history: List<ChatMessage> = emptyList(),
        responseStyle: String = "concise",
        language: String = "auto",
        conversationSummary: String? = null
    ): AssistantResult = withContext(Dispatchers.IO) {
        settings?.let { baseUrl = it.baseUrl; apiKey = it.apiKey }
        var connection: HttpURLConnection? = null
        try {
            // Build JSON payload before opening socket so local serialization never leaks connections
            val rootObj = JSONObject().apply {
                put("message", message)
                put("responseStyle", responseStyle)
                put("language", language)
                if (!conversationSummary.isNullOrBlank()) {
                    put("conversationSummary", conversationSummary)
                }
                val historyArray = JSONArray()
                for (item in history) {
                    val msgObj = JSONObject().apply {
                        put("role", item.role)
                        put("content", item.content)
                    }
                    historyArray.put(msgObj)
                }
                put("history", historyArray)
            }
            val bodyBytes = rootObj.toString().toByteArray(Charsets.UTF_8)

            val url = URL("$baseUrl/api/assistant/interact")
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
                // Prevent Android HttpURLConnection / OkHttp from pooling stale sockets across ADB reverse restarts
                setRequestProperty("Connection", "close")
                if (apiKey.isNotBlank()) setRequestProperty("X-EVE-API-KEY", apiKey)
                useCaches = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = INTERACT_READ_TIMEOUT_MS
                doOutput = true
                doInput = true
                setFixedLengthStreamingMode(bodyBytes.size)
            }

            // Send fixed-length request body and close stream immediately
            connection.outputStream.use { out ->
                out.write(bodyBytes)
                out.flush()
            }

            val statusCode = connection.responseCode
            val isSuccess = statusCode in 200..299

            val stream = if (isSuccess) connection.inputStream else connection.errorStream
            val responseText = stream?.use { s ->
                BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { it.readText() }
            }.orEmpty()

            if (responseText.isBlank()) {
                return@withContext if (isSuccess) {
                    AssistantResult.Error(
                        message = "Received an empty response from EVE backend.",
                        errorKind = AiErrorKind.UNEXPECTED_RESPONSE,
                        httpStatusCode = statusCode
                    )
                } else {
                    AssistantResult.Error(
                        message = httpStatusMessage(statusCode),
                        errorKind = classifyHttpStatus(statusCode),
                        httpStatusCode = statusCode
                    )
                }
            }

            val json = try {
                JSONObject(responseText)
            } catch (_: JSONException) {
                return@withContext if (isSuccess) {
                    AssistantResult.Error(
                        message = "Received an unexpected non-JSON response from EVE backend.",
                        errorKind = AiErrorKind.UNEXPECTED_RESPONSE,
                        httpStatusCode = statusCode
                    )
                } else {
                    AssistantResult.Error(
                        message = httpStatusMessage(statusCode),
                        errorKind = classifyHttpStatus(statusCode),
                        httpStatusCode = statusCode
                    )
                }
            }

            if (isSuccess && json.optBoolean("success", false)) {
                try {
                    val respObj = json.getJSONObject("response")
                    val text = respObj.getString("text")
                    val provider = respObj.getString("provider")
                    val model = respObj.getString("model")
                    val latencyMs = respObj.optLong("latencyMs", 0)
                    val fallbackCount = respObj.optInt("fallbackCount", 0)

                    val tokensObj = respObj.optJSONObject("tokens")
                    val tokens = TokenUsage(
                        promptTokens = tokensObj?.optInt("promptTokens", 0) ?: 0,
                        completionTokens = tokensObj?.optInt("completionTokens", 0) ?: 0,
                        totalTokens = tokensObj?.optInt("totalTokens", 0) ?: 0,
                        isEstimated = tokensObj?.optBoolean("isEstimated", true) ?: true
                    )

                    val fallbackHistory = parseFallbackHistory(respObj.optJSONArray("fallbackHistory"))
                    val actionObj = respObj.optJSONObject("action")
                    val action = actionObj?.let { parseStructuredAction(it) }
                    val planSteps = parseStructuredPlanSteps(respObj.optJSONArray("planSteps"))
                    val summary = respObj.optString("conversationSummary", "")
                        .takeIf { it.isNotBlank() && it != "null" }

                    AssistantResult.Success(
                        InteractResponse(
                            text = text,
                            provider = provider,
                            model = model,
                            latencyMs = latencyMs,
                            fallbackCount = fallbackCount,
                            fallbackHistory = fallbackHistory,
                            tokens = tokens,
                            action = action,
                            planSteps = planSteps,
                            conversationSummary = summary
                        )
                    )
                } catch (_: JSONException) {
                    AssistantResult.Error(
                        message = "EVE backend returned an incomplete response payload.",
                        errorKind = AiErrorKind.UNEXPECTED_RESPONSE,
                        httpStatusCode = statusCode
                    )
                }
            } else {
                val errorMsg = sanitizeErrorMessage(
                    json.optString("error", "").ifBlank { httpStatusMessage(statusCode) }
                )
                val fallbackHistory = parseFallbackHistory(json.optJSONArray("fallbackHistory"))
                val errorKind = classifyErrorResponse(statusCode, isSuccess, fallbackHistory)
                AssistantResult.Error(
                    message = errorMsg,
                    fallbackHistory = fallbackHistory,
                    errorKind = errorKind,
                    httpStatusCode = statusCode
                )
            }
        } catch (e: Exception) {
            val (kind, message) = classifyTransportException(e)
            AssistantResult.Error(
                message = message,
                fallbackHistory = emptyList(),
                errorKind = kind
            )
        } finally {
            try {
                connection?.disconnect()
            } catch (_: Exception) {
                // Ignore disconnect cleanup exceptions
            }
        }
    }

    suspend fun fetchUsageDashboard(): UsageResult = withContext(Dispatchers.IO) {
        settings?.let { baseUrl = it.baseUrl; apiKey = it.apiKey }
        try {
            val summaryJson = httpGetJson("$baseUrl/api/usage/summary")
            val providersJson = httpGetJson("$baseUrl/api/usage/providers")

            if (!summaryJson.optBoolean("success", false) || !providersJson.optBoolean("success", false)) {
                val err = summaryJson.optString("error")
                    .ifBlank { providersJson.optString("error", "Failed to load usage telemetry") }
                return@withContext UsageResult.Error(sanitizeErrorMessage(err))
            }

            val sumData = summaryJson.getJSONObject("data")
            val totalsObj = sumData.optJSONObject("totals")
            val summary = UsageSummary(
                status = sumData.optString("status", "operational"),
                zeroCostModeEnabled = sumData.optBoolean("zeroCostModeEnabled", false),
                costTrackingAvailable = sumData.optBoolean("costTrackingAvailable", false),
                totals = UsageTotals(
                    totalRequests = totalsObj?.optInt("totalRequests", 0) ?: 0,
                    totalSuccesses = totalsObj?.optInt("totalSuccesses", 0) ?: 0,
                    totalErrors = totalsObj?.optInt("totalErrors", 0) ?: 0,
                    totalTokens = totalsObj?.optInt("totalTokens", 0) ?: 0
                ),
                recentRecordsCount = sumData.optInt("recentRecordsCount", 0),
                lastUpdated = sumData.optString("lastUpdated").takeIf { it.isNotBlank() && it != "null" }
            )

            val provData = providersJson.getJSONObject("data")
            val providersList = buildList {
                val keys = provData.keys()
                while (keys.hasNext()) {
                    val name = keys.next()
                    val obj = provData.getJSONObject(name)
                    add(
                        ProviderUsageStats(
                            provider = name,
                            requests = obj.optInt("requests", 0),
                            successes = obj.optInt("successes", 0),
                            errors = obj.optInt("errors", 0),
                            promptTokens = obj.optInt("promptTokens", 0),
                            completionTokens = obj.optInt("completionTokens", 0),
                            totalTokens = obj.optInt("totalTokens", 0),
                            avgLatencyMs = obj.optLong("avgLatencyMs", 0L),
                            rateLimitHits = obj.optInt("rateLimitHits", 0)
                        )
                    )
                }
            }.sortedByDescending { it.requests }

            UsageResult.Success(UsageDashboardData(summary = summary, providers = providersList))
        } catch (e: Exception) {
            val (_, message) = classifyTransportException(e)
            UsageResult.Error(message)
        }
    }

    private fun httpGetJson(fullUrl: String): JSONObject {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Connection", "close")
                if (apiKey.isNotBlank()) setRequestProperty("X-EVE-API-KEY", apiKey)
                useCaches = false
                connectTimeout = USAGE_CONNECT_TIMEOUT_MS
                readTimeout = USAGE_READ_TIMEOUT_MS
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { s ->
                BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { it.readText() }
            }.orEmpty()
            if (body.isBlank()) {
                throw IOException("Empty HTTP $code response from usage endpoint")
            }
            JSONObject(body)
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
                // Ignore disconnect cleanup exceptions
            }
        }
    }

    private fun parseStructuredAction(obj: JSONObject): StructuredAction? {
        val type = obj.optString("type", "").trim()
        if (type.isBlank()) return null
        val paramsObj = obj.optJSONObject("params")
        val params = buildMap<String, String> {
            if (paramsObj != null) {
                val keys = paramsObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    put(key, paramsObj.optString(key, ""))
                }
            }
        }
        val clarification = obj.optString("clarificationQuestion", "")
            .takeIf { it.isNotBlank() && it != "null" }
        return StructuredAction(
            type = type,
            params = params,
            requiresConfirmation = obj.optBoolean("requiresConfirmation", true),
            clarificationQuestion = clarification
        )
    }

    private fun parseStructuredPlanSteps(arr: JSONArray?): List<StructuredAction> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length().coerceAtMost(5)) {
                val obj = arr.optJSONObject(i) ?: continue
                parseStructuredAction(obj)?.let { add(it) }
            }
        }
    }

    private fun parseFallbackHistory(fallbackArray: JSONArray?): List<FallbackStep> {
        if (fallbackArray == null) return emptyList()
        val list = mutableListOf<FallbackStep>()
        for (i in 0 until fallbackArray.length()) {
            val stepObj = fallbackArray.optJSONObject(i) ?: continue
            list.add(
                FallbackStep(
                    provider = stepObj.optString("provider", "unknown"),
                    model = stepObj.optString("model", ""),
                    reason = sanitizeErrorMessage(stepObj.optString("reason", "")),
                    category = stepObj.optString("category", ""),
                    durationMs = stepObj.optLong("durationMs", 0)
                )
            )
        }
        return list
    }

    internal fun classifyErrorResponse(
        statusCode: Int,
        isSuccess: Boolean,
        fallbackHistory: List<FallbackStep>
    ): AiErrorKind {
        if (fallbackHistory.isNotEmpty()) {
            val categories = fallbackHistory.map { it.category.uppercase() }
            return when {
                categories.all { it == "AUTH_ERROR" } -> AiErrorKind.PROVIDER_AUTH_ERROR
                categories.all { it == "RATE_LIMIT" } -> AiErrorKind.PROVIDER_RATE_LIMIT
                fallbackHistory.size >= 2 -> AiErrorKind.ALL_PROVIDERS_EXHAUSTED
                else -> AiErrorKind.HTTP_ERROR
            }
        }

        if (isSuccess) {
            return AiErrorKind.UNEXPECTED_RESPONSE
        }

        return classifyHttpStatus(statusCode)
    }

    private fun classifyHttpStatus(statusCode: Int): AiErrorKind {
        return when (statusCode) {
            401, 403 -> AiErrorKind.PROVIDER_AUTH_ERROR
            429 -> AiErrorKind.PROVIDER_RATE_LIMIT
            else -> AiErrorKind.HTTP_ERROR
        }
    }

    private fun httpStatusMessage(statusCode: Int): String {
        return when (statusCode) {
            401, 403 -> "Authentication rejected by EVE backend (HTTP $statusCode)."
            429 -> "Rate limit exceeded (HTTP 429)."
            else -> "EVE backend returned HTTP $statusCode."
        }
    }

    internal fun classifyTransportException(e: Throwable): Pair<AiErrorKind, String> {
        if (e is JSONException) {
            return AiErrorKind.UNEXPECTED_RESPONSE to
                "Received an unexpected response format from EVE backend."
        }

        val rawMsg = e.message.orEmpty()
        return when {
            e is ConnectException || e is NoRouteToHostException || e is UnknownHostException ->
                AiErrorKind.BACKEND_CONNECTION_ERROR to
                    "Cannot connect to EVE backend at $baseUrl. Ensure the backend server is running and ADB reverse is active."

            e is SocketTimeoutException ->
                AiErrorKind.BACKEND_CONNECTION_ERROR to
                    "Connection to EVE backend at $baseUrl timed out. Ensure the backend server is running."

            e is EOFException ||
                e is ProtocolException ||
                e is SocketException ||
                rawMsg.contains("unexpected end of stream", ignoreCase = true) ||
                rawMsg.contains("connection reset", ignoreCase = true) ||
                rawMsg.contains("broken pipe", ignoreCase = true) ||
                rawMsg.contains("com.android.okhttp", ignoreCase = true) ||
                rawMsg.contains("Address@", ignoreCase = true) ->
                AiErrorKind.BACKEND_CONNECTION_ERROR to
                    "Connection to EVE backend at $baseUrl dropped unexpectedly. Verify the backend server is running and retry."

            e is IOException ->
                AiErrorKind.BACKEND_CONNECTION_ERROR to
                    "Network connection to EVE backend at $baseUrl failed. Ensure the backend server is running and retry."

            else ->
                AiErrorKind.UNEXPECTED_RESPONSE to
                    sanitizeErrorMessage(rawMsg.ifBlank { "Unexpected error communicating with EVE backend." })
        }
    }

    internal fun sanitizeErrorMessage(message: String): String {
        val cleaned = message
            .replace(Regex("""on\s+com\.android\.okhttp\.[^\s]+""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""com\.android\.okhttp\.[A-Za-z0-9_.$@]+""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""Address@[0-9a-fA-F]+""", RegexOption.IGNORE_CASE), "")
            .trim()
        return cleaned.ifBlank { "Connection to EVE backend was interrupted. Please verify the backend is running." }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val INTERACT_READ_TIMEOUT_MS = 40_000
        private const val USAGE_CONNECT_TIMEOUT_MS = 5_000
        private const val USAGE_READ_TIMEOUT_MS = 8_000
    }
}

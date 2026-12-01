package com.eve.assistant.data.api

import com.eve.assistant.data.model.AiErrorKind
import com.eve.assistant.data.model.AssistantResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

class AssistantApiClientTest {

    @Test
    fun interact_networkDisconnect_returnsBackendConnectionErrorWithEmptyFallbackHistory() = runTest {
        // Reserve an ephemeral free port then immediately close it so connection is refused
        val freePort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val client = AssistantApiClient(baseUrl = "http://127.0.0.1:$freePort")

        val result = client.interact("Hello EVE")
        assertTrue(result is AssistantResult.Error)
        val err = result as AssistantResult.Error
        assertTrue(err.fallbackHistory.isEmpty())
        assertEquals(AiErrorKind.BACKEND_CONNECTION_ERROR, err.errorKind)
        assertFalse(err.message.contains("com.android.okhttp"))
        assertFalse(err.message.contains("Address@"))
    }

    @Test
    fun interact_unexpectedEndOfStream_returnsBackendConnectionErrorAndSanitizesOkHttpInternals() = runTest {
        val serverSocket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val port = serverSocket.localPort
        val executor = Executors.newSingleThreadExecutor()

        executor.submit {
            try {
                val clientSocket = serverSocket.accept()
                // Read headers briefly or immediately close to simulate premature EOF / ADB reverse reset
                clientSocket.close()
            } catch (_: Exception) {
            }
        }

        try {
            val client = AssistantApiClient(baseUrl = "http://127.0.0.1:$port")
            val result = client.interact("Hello EVE")

            assertTrue(result is AssistantResult.Error)
            val err = result as AssistantResult.Error
            assertTrue(err.fallbackHistory.isEmpty())
            assertEquals(AiErrorKind.BACKEND_CONNECTION_ERROR, err.errorKind)
            assertFalse(err.message.contains("com.android.okhttp"))
            assertFalse(err.message.contains("Address@"))

            // Also verify direct classification & sanitization of Android's internal OkHttp Address exception
            val (kind, msg) = client.classifyTransportException(
                IOException("unexpected end of stream on com.android.okhttp.Address@9f4c12a8")
            )
            assertEquals(AiErrorKind.BACKEND_CONNECTION_ERROR, kind)
            assertFalse(msg.contains("com.android.okhttp"))
            assertFalse(msg.contains("Address@"))
        } finally {
            serverSocket.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun interact_backendRestartBetweenRequests_sendsConnectionCloseAndRecoversCleanly() = runTest {
        val probe = ServerSocket()
        probe.reuseAddress = true
        probe.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        val port = probe.localPort
        probe.close()

        val observedHeaders = CopyOnWriteArrayList<String>()
        val successJson = """
            {
              "success": true,
              "response": {
                "text": "I am online and ready.",
                "provider": "groq",
                "model": "llama-3.3-70b-versatile",
                "latencyMs": 42,
                "fallbackCount": 0,
                "fallbackHistory": [],
                "tokens": { "promptTokens": 5, "completionTokens": 6, "totalTokens": 11, "isEstimated": false }
              }
            }
        """.trimIndent()

        fun startSingleRequestServer(): Thread {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
            return Thread {
                ss.use { server ->
                    server.accept().use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
                        val headerLines = StringBuilder()
                        var contentLength = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            headerLines.append(line).append("\n")
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLength > 0) {
                            val buf = CharArray(contentLength)
                            var readTotal = 0
                            while (readTotal < contentLength) {
                                val r = reader.read(buf, readTotal, contentLength - readTotal)
                                if (r == -1) break
                                readTotal += r
                            }
                        }
                        observedHeaders.add(headerLines.toString())

                        val bodyBytes = successJson.toByteArray(StandardCharsets.UTF_8)
                        val resp = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/json\r\n" +
                            "Content-Length: ${bodyBytes.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        sock.getOutputStream().write(resp.toByteArray(StandardCharsets.US_ASCII))
                        sock.getOutputStream().write(bodyBytes)
                        sock.getOutputStream().flush()
                    }
                }
            }.also { it.start() }
        }

        val client = AssistantApiClient(baseUrl = "http://127.0.0.1:$port")

        // 1. Initial backend instance handles request
        val t1 = startSingleRequestServer()
        val res1 = client.interact("First query")
        t1.join(3000)
        assertTrue(res1 is AssistantResult.Success)
        assertEquals("I am online and ready.", (res1 as AssistantResult.Success).response.text)
        assertTrue(observedHeaders.any { it.contains("Connection: close", ignoreCase = true) })
        assertTrue(observedHeaders.any { it.contains("Content-Length:", ignoreCase = true) })

        // 2. Backend stops / is offline between requests
        val res2 = client.interact("While restarted")
        assertTrue(res2 is AssistantResult.Error)
        assertEquals(AiErrorKind.BACKEND_CONNECTION_ERROR, (res2 as AssistantResult.Error).errorKind)
        assertTrue(res2.fallbackHistory.isEmpty())

        // 3. Backend restarts on same port — next request must recover without stale pooled socket errors
        val t3 = startSingleRequestServer()
        val res3 = client.interact("After restart")
        t3.join(3000)
        assertTrue(res3 is AssistantResult.Success)
        assertEquals("I am online and ready.", (res3 as AssistantResult.Success).response.text)
    }

    @Test
    fun interact_distinguishesHttpErrorAndGenuineProviderExhaustionAndUnexpectedPayload() = runTest {
        suspend fun respondOnce(statusLine: String, body: String): AssistantResult {
            val serverSocket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
            val port = serverSocket.localPort
            val t = Thread {
                serverSocket.use { ss ->
                    ss.accept().use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
                        var contentLength = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLength > 0) {
                            val buf = CharArray(contentLength)
                            var read = 0
                            while (read < contentLength) {
                                val r = reader.read(buf, read, contentLength - read)
                                if (r == -1) break
                                read += r
                            }
                        }
                        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
                        val headers = "HTTP/1.1 $statusLine\r\n" +
                            "Content-Type: application/json\r\n" +
                            "Content-Length: ${bodyBytes.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        sock.getOutputStream().write(headers.toByteArray(StandardCharsets.US_ASCII))
                        sock.getOutputStream().write(bodyBytes)
                        sock.getOutputStream().flush()
                    }
                }
            }
            t.start()
            return AssistantApiClient(baseUrl = "http://127.0.0.1:$port").interact("test").also {
                t.join(3000)
            }
        }

        // HTTP 500 with empty fallbackHistory -> HTTP_ERROR
        val http500 = respondOnce("500 Internal Server Error", """{"success":false,"error":"Internal failure"}""")
        assertTrue(http500 is AssistantResult.Error)
        assertEquals(AiErrorKind.HTTP_ERROR, (http500 as AssistantResult.Error).errorKind)
        assertEquals(500, http500.httpStatusCode)

        // HTTP 503 with multi-provider fallbackHistory -> ALL_PROVIDERS_EXHAUSTED
        val exhausted = respondOnce(
            "503 Service Unavailable",
            """
            {
              "success": false,
              "error": "All AI providers failed or are unavailable.",
              "fallbackHistory": [
                {"provider":"groq","model":"llama-3.3-70b-versatile","reason":"429","category":"RATE_LIMIT","durationMs":100},
                {"provider":"ollama","model":"qwen2.5:7b","reason":"offline","category":"NETWORK_ERROR","durationMs":15}
              ]
            }
            """.trimIndent()
        )
        assertTrue(exhausted is AssistantResult.Error)
        assertEquals(AiErrorKind.ALL_PROVIDERS_EXHAUSTED, (exhausted as AssistantResult.Error).errorKind)
        assertEquals(2, exhausted.fallbackHistory.size)

        // HTTP 200 with malformed/non-JSON body -> UNEXPECTED_RESPONSE
        val unexpected = respondOnce("200 OK", "<html>Bad Proxy</html>")
        assertTrue(unexpected is AssistantResult.Error)
        assertEquals(AiErrorKind.UNEXPECTED_RESPONSE, (unexpected as AssistantResult.Error).errorKind)
    }

    @Test
    fun interact_parsesStructuredActionAndConversationSummaryFromBackend() = runTest {
        val serverSocket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val port = serverSocket.localPort
        var capturedRequestBody = ""
        val serverThread = Thread {
            serverSocket.use { ss ->
                ss.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
                    var contentLength = 0
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                        }
                    }
                    if (contentLength > 0) {
                        val buf = CharArray(contentLength)
                        var read = 0
                        while (read < contentLength) {
                            val r = reader.read(buf, read, contentLength - read)
                            if (r == -1) break
                            read += r
                        }
                        capturedRequestBody = String(buf, 0, read)
                    }
                    val respJson = """
                        {
                          "success": true,
                          "response": {
                            "text": "Should I call Rahul?",
                            "provider": "gemini",
                            "model": "gemini-2.5-flash",
                            "latencyMs": 95,
                            "fallbackCount": 0,
                            "fallbackHistory": [],
                            "tokens": { "promptTokens": 12, "completionTokens": 8, "totalTokens": 20, "isEstimated": false },
                            "conversationSummary": "User asked about Rahul.",
                            "action": {
                              "type": "call_contact",
                              "params": { "contactName": "Rahul" },
                              "requiresConfirmation": true
                            }
                          }
                        }
                    """.trimIndent()
                    val bodyBytes = respJson.toByteArray(StandardCharsets.UTF_8)
                    val headers = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${bodyBytes.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    sock.getOutputStream().write(headers.toByteArray(StandardCharsets.US_ASCII))
                    sock.getOutputStream().write(bodyBytes)
                    sock.getOutputStream().flush()
                }
            }
        }.also { it.start() }

        val client = AssistantApiClient(baseUrl = "http://127.0.0.1:$port")
        val result = client.interact(
            message = "Call Rahul please",
            responseStyle = "balanced",
            language = "hi",
            conversationSummary = "Previous topic: contacts"
        )
        serverThread.join(3000)

        assertTrue(capturedRequestBody.contains(""""responseStyle":"balanced""""))
        assertTrue(capturedRequestBody.contains(""""language":"hi""""))
        assertTrue(capturedRequestBody.contains(""""conversationSummary":"Previous topic: contacts""""))

        assertTrue(result is AssistantResult.Success)
        val ok = (result as AssistantResult.Success).response
        assertEquals("User asked about Rahul.", ok.conversationSummary)
        assertEquals("call_contact", ok.action?.type)
        assertEquals("Rahul", ok.action?.params?.get("contactName"))
        assertEquals(true, ok.action?.requiresConfirmation)
    }
}

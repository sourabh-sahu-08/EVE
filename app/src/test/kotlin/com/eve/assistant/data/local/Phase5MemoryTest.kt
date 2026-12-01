package com.eve.assistant.data.local

import com.eve.assistant.data.model.AssistantResult
import com.eve.assistant.data.model.ChatMessage
import com.eve.assistant.data.model.InteractResponse
import com.eve.assistant.data.model.TokenUsage
import com.eve.assistant.data.model.UsageResult
import com.eve.assistant.data.repository.AssistantRepository
import com.eve.assistant.tools.IntentClassifier
import com.eve.assistant.tools.MemoryTool
import com.eve.assistant.tools.ToolExecutor
import com.eve.assistant.tools.ToolIntent
import com.eve.assistant.ui.home.HomeViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Phase5MemoryTest {

    private class InMemoryRecordStorage : MemoryRecordStorage {
        private val rows = linkedMapOf<String, MemoryRecordRow>()

        override fun readAllRows(): List<MemoryRecordRow> = rows.values.toList()

        override fun upsertRow(row: MemoryRecordRow) {
            rows[row.id] = row
        }

        override fun deleteRow(id: String) {
            rows.remove(id)
        }

        override fun clearAll() {
            rows.clear()
        }
    }

    private class RecordingAssistantRepository : AssistantRepository {
        var lastHistory: List<ChatMessage> = emptyList()
        var callCount: Int = 0

        override fun setServerUrl(url: String) {}
        override fun getServerUrl(): String = "http://127.0.0.1:3000"

        override suspend fun interact(
            message: String,
            history: List<ChatMessage>,
            responseStyle: String,
            language: String,
            conversationSummary: String?
        ): AssistantResult {
            callCount++
            lastHistory = history
            return AssistantResult.Success(
                InteractResponse(
                    text = "Checked locally.",
                    provider = "groq",
                    model = "llama-3.1-8b-instant",
                    latencyMs = 12,
                    fallbackCount = 0,
                    fallbackHistory = emptyList(),
                    tokens = TokenUsage(10, 5, 15, isEstimated = false)
                )
            )
        }

        override suspend fun fetchUsageDashboard(): UsageResult = UsageResult.Error("Not used in test")
    }

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun encryptedStore_encryptsAtRestAndPersistsStructuredFieldsAcrossReload() {
        var nowMs = 1_700_000_000_000L
        val storage = InMemoryRecordStorage()
        val cipher = JvmAesGcmMemoryCipher()
        val store1 = EncryptedSemanticMemoryStore(storage, cipher) { nowMs }

        val saved = store1.saveStructured(
            text = "My thesis supervisor is Dr. Mehta at IIT",
            category = MemoryCategory.WORK_STUDIES,
            importanceScore = 5,
            expiresAtEpochMs = nowMs + 86_400_000L,
            sourceConversationRef = "voice-session-42",
            isUserApproved = true
        )

        val rawRows = storage.readAllRows()
        assertEquals(1, rawRows.size)
        assertFalse(rawRows[0].encryptedContent.contains("Mehta"))
        assertTrue(rawRows[0].encryptedContent.startsWith("v1:"))
        assertFalse(rawRows[0].encryptedSourceRef!!.contains("voice-session-42"))

        // Advance clock 10 minutes and reload via a new store instance backed by same storage & cipher
        nowMs += 600_000L
        val store2 = EncryptedSemanticMemoryStore(storage, cipher) { nowMs }
        val reloaded = store2.all()
        assertEquals(1, reloaded.size)
        assertEquals(saved.id, reloaded[0].id)
        assertEquals("My thesis supervisor is Dr. Mehta at IIT", reloaded[0].text)
        assertEquals(MemoryCategory.WORK_STUDIES, reloaded[0].category)
        assertEquals(5, reloaded[0].importanceScore)
        assertEquals("voice-session-42", reloaded[0].sourceConversationRef)

        val matches = store2.relevant("supervisor IIT", limit = 3)
        assertEquals(1, matches.size)
        assertEquals(nowMs, matches[0].lastAccessedEpochMs)
    }

    @Test
    fun encryptedStore_excludesExpiredMemoriesAndHandlesKeyLossGracefully() {
        var nowMs = 1_000_000L
        val storage = InMemoryRecordStorage()
        val cipher = JvmAesGcmMemoryCipher()
        val store = EncryptedSemanticMemoryStore(storage, cipher) { nowMs }

        store.saveStructured(
            text = "Dentist appointment tomorrow",
            category = MemoryCategory.ROUTINES,
            importanceScore = 4,
            expiresAtEpochMs = nowMs + 5_000L
        )
        store.saveStructured(
            text = "I prefer concise responses",
            category = MemoryCategory.PREFERENCES,
            importanceScore = 5,
            expiresAtEpochMs = null
        )

        assertEquals(2, store.all().size)

        // Advance beyond the 5s TTL
        nowMs += 10_000L
        val activeAfterExpiry = store.all()
        assertEquals(1, activeAfterExpiry.size)
        assertEquals("I prefer concise responses", activeAfterExpiry[0].text)

        // Simulate Android Keystore key invalidation/loss
        cipher.rotateOrInvalidateKeyForTest()
        val afterKeyLoss = store.all()
        assertTrue(afterKeyLoss.isEmpty())
        assertTrue(store.hasKeyError())
    }

    @Test
    fun sensitiveMemoryGuard_blocksPasswordsApiKeysTokensAndCards() {
        val store = EncryptedSemanticMemoryStore(InMemoryRecordStorage(), JvmAesGcmMemoryCipher())
        val tool = MemoryTool(store)

        val sensitiveInputs = listOf(
            "My WiFi password is supersecret99",
            "My OpenAI api_key is sk-proj1234567890abcdef",
            "My Groq token is gsk_abcdefghijklmnop1234",
            "My Visa card is 4532 1234 5678 9012"
        )

        for (secret in sensitiveInputs) {
            assertTrue("Expected sensitive detection for: $secret", SensitiveMemoryGuard.isSensitive(secret))
            val pending = tool.prepareSaveMemory(secret)
            assertTrue(pending.confirmationPrompt.contains("security", ignoreCase = true))
            val result = pending.execute()
            assertFalse(result.handled)
            assertTrue(store.all().isEmpty())
        }
    }

    @Test
    fun memoryToolAndExecutor_requireExplicitConsentForSaveUpdateDeleteAndHandleHindi() {
        val store = EncryptedSemanticMemoryStore(InMemoryRecordStorage(), JvmAesGcmMemoryCipher())
        val executor = ToolExecutor(semanticMemoryStore = store)

        // 1. Save with cancellation first -> must NOT persist
        val askSave = executor.tryHandle("Remember that my bike color is matte black")
        assertNotNull(askSave)
        assertTrue(askSave!!.requiresConfirmation)
        assertEquals(0, store.all().size)

        val cancelled = executor.tryHandle("no")
        assertNotNull(cancelled)
        assertEquals(0, store.all().size)

        // 2. Save with approval
        val askSave2 = executor.tryHandle("Remember that my bike color is matte black")
        assertTrue(askSave2!!.requiresConfirmation)
        val confirmedSave = executor.tryHandle("yes")
        assertNotNull(confirmedSave)
        assertTrue(confirmedSave!!.handled)
        assertEquals(1, store.all().size)

        // 3. Search locally
        val searchRes = executor.tryHandle("What do you remember about my bike?")
        assertNotNull(searchRes)
        assertFalse(searchRes!!.requiresConfirmation)
        assertTrue(searchRes.spokenResponse.contains("matte black"))

        // 4. Update with approval
        val askUpdate = executor.tryHandle("Update memory about bike to my bike color is emerald green")
        assertNotNull(askUpdate)
        assertTrue(askUpdate!!.requiresConfirmation)
        executor.tryHandle("confirm")
        assertEquals("my bike color is emerald green", store.all().first().text)

        // 5. Delete with approval
        val askDelete = executor.tryHandle("Forget that my bike color is emerald green")
        assertNotNull(askDelete)
        assertTrue(askDelete!!.requiresConfirmation)
        executor.tryHandle("yes")
        assertEquals(0, store.all().size)

        // 6. Hindi commands classify and execute properly
        val classifier = IntentClassifier()
        assertTrue(classifier.classify("याद रखो कि मुझे कॉफी पसंद है") is ToolIntent.SaveMemory)
        assertTrue(classifier.classify("मेरी यादें दिखाओ") is ToolIntent.ListMemories)
        assertTrue(classifier.classify("इस बातचीत को याद मत रखना") is ToolIntent.DoNotRememberConversation)
    }

    @Test
    fun homeViewModel_isolatesPersonalMemoriesFromCloudByDefaultUntilExplicitOptIn() = runTest {
        val repo = RecordingAssistantRepository()
        val memoryStore = EncryptedSemanticMemoryStore(InMemoryRecordStorage(), JvmAesGcmMemoryCipher())
        memoryStore.saveStructured(
            text = "My favorite color is electric cyan",
            category = MemoryCategory.PREFERENCES,
            importanceScore = 5
        )
        val conversationStore = InMemoryConversationMemoryStore()
        val prefsStore = InMemoryAssistantPreferencesStore(
            AssistantPreferences(allowCloudMemorySharing = false)
        )
        val executor = ToolExecutor(semanticMemoryStore = memoryStore)

        val vm = HomeViewModel(
            assistantRepository = repo,
            toolExecutor = executor,
            memoryStore = conversationStore,
            preferencesStore = prefsStore,
            semanticMemoryStore = memoryStore
        )

        // Default privacy: personal memories MUST NOT be uploaded to cloud AI
        vm.processAiQuery("What is my favorite color?")
        advanceUntilIdle()
        assertEquals(1, repo.callCount)
        assertTrue(
            "Personal memories should stay local when allowCloudMemorySharing is false",
            repo.lastHistory.none { it.role == "system" && it.content.contains("electric cyan") }
        )

        // User explicitly opts in -> matching fact may now be sent as relevant system context
        prefsStore.update { it.copy(allowCloudMemorySharing = true) }
        vm.processAiQuery("Tell me my favorite color")
        advanceUntilIdle()
        assertEquals(2, repo.callCount)
        assertTrue(
            repo.lastHistory.any { it.role == "system" && it.content.contains("electric cyan") }
        )

        // "Don't remember this conversation" opt-out must NOT add to conversation memory
        val pairsBefore = conversationStore.toPromptHistory().size
        vm.processAiQuery("Don't remember this conversation")
        advanceUntilIdle()
        assertEquals(pairsBefore, conversationStore.toPromptHistory().size)
    }
}

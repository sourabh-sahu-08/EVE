package com.eve.assistant

import com.eve.assistant.data.local.InMemoryConversationMemoryStore
import com.eve.assistant.data.model.UsageResult
import com.eve.assistant.tools.BatterySnapshot
import com.eve.assistant.tools.DeviceInfoProvider
import com.eve.assistant.tools.DeviceInfoTool
import com.eve.assistant.tools.InMemoryNotesStore
import com.eve.assistant.tools.NetworkTransport
import com.eve.assistant.tools.ProductivityTool
import com.eve.assistant.tools.ToolExecutor
import com.eve.assistant.ui.history.HistoryFilter
import com.eve.assistant.ui.history.HistorySession
import com.eve.assistant.ui.history.HistoryViewModel
import com.eve.assistant.ui.home.FakeAssistantRepository
import com.eve.assistant.ui.home.FakeSpeechEngine
import com.eve.assistant.ui.home.FakeTextToSpeechEngine
import com.eve.assistant.ui.home.HomeViewModel
import com.eve.assistant.ui.usage.UsageViewModel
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Calendar

@OptIn(ExperimentalCoroutinesApi::class)
class Phase6MemoryUsageTest {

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
    fun conversationMemoryStore_capsAt50EntriesAndBuildsChronologicalPromptHistory() {
        val store = InMemoryConversationMemoryStore()
        for (i in 1..60) {
            store.appendSession(HistorySession("id-$i", "Query $i", "Answer $i", "10:00 AM"))
        }

        val loaded = store.loadSessions()
        assertEquals(50, loaded.size)
        // Newest session first
        assertEquals("id-60", loaded.first().id)

        val promptHistory = store.toPromptHistory(maxPairs = 2)
        assertEquals(4, promptHistory.size)
        assertEquals("user", promptHistory[0].role)
        assertEquals("Query 59", promptHistory[0].content)
        assertEquals("assistant", promptHistory[1].role)
        assertEquals("Answer 59", promptHistory[1].content)
        assertEquals("Query 60", promptHistory[2].content)
    }

    @Test
    fun conversationMemoryStore_supportsEditDeleteAndExport() {
        val store = InMemoryConversationMemoryStore()
        val session = HistorySession("s1", "Original question", "Original answer", "10:00 AM")
        store.appendSession(session)

        store.updateSession(session.copy(userQuery = "Edited question", eveResponse = "Edited answer"))
        assertEquals("Edited question", store.toPromptHistory(1).first().content)
        assertTrue(store.exportAsText().contains("Edited answer"))

        store.deleteSession("s1")
        assertTrue(store.loadSessions().isEmpty())
        assertEquals("", store.exportAsText())
    }

    @Test
    fun todayFilter_onlyIncludesSessionsFromTheCurrentLocalDay() {
        val now = System.currentTimeMillis()
        val todayStart = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val store = InMemoryConversationMemoryStore().apply {
            appendSession(HistorySession("today", "Today", "Answer", "now", createdAtEpochMs = now))
            appendSession(HistorySession("yesterday", "Yesterday", "Answer", "then", createdAtEpochMs = todayStart - 1))
            appendSession(HistorySession("legacy", "Legacy", "Answer", "10:00 AM"))
        }
        val viewModel = HistoryViewModel(store)

        viewModel.onFilterSelected(HistoryFilter.TODAY)

        assertEquals(listOf("today"), viewModel.uiState.value.filteredSessions.map { it.id })
    }

    @Test
    fun homeViewModel_readsEditedMemoryFromStoreForEachRequest() = runTest {
        val memory = InMemoryConversationMemoryStore().apply {
            appendSession(HistorySession("s1", "Original question", "Original answer", "10:00 AM"))
            updateSession(HistorySession("s1", "Edited question", "Edited answer", "10:00 AM"))
        }
        val repo = FakeAssistantRepository()
        val viewModel = HomeViewModel(
            speechManager = FakeSpeechEngine(),
            ttsManager = FakeTextToSpeechEngine(),
            assistantRepository = repo,
            memoryStore = memory
        )

        viewModel.processAiQuery("Tell me a story")
        advanceUntilIdle()

        assertEquals("Edited question", repo.lastHistory.first().content)
        assertFalse(repo.lastHistory.any { it.content == "Original question" })
    }

    @Test
    fun historyViewModel_loadsPersistedSessionsAndPersistsFavoritesAndClear() {
        val store = InMemoryConversationMemoryStore()
        store.appendSession(HistorySession("s1", "Battery level", "Your battery is 90%.", "09:00 AM"))
        store.appendSession(HistorySession("s2", "Explain stars", "Stars fuse hydrogen.", "09:05 AM"))

        val vm = HistoryViewModel(store)
        assertEquals(2, vm.uiState.value.sessions.size)

        vm.toggleFavorite("s1")
        assertTrue(store.loadSessions().first { it.id == "s1" }.isFavorite)

        vm.onFilterSelected(HistoryFilter.FAVORITES)
        assertEquals(1, vm.uiState.value.filteredSessions.size)
        assertEquals("s1", vm.uiState.value.filteredSessions.first().id)

        vm.clearHistory()
        assertTrue(store.loadSessions().isEmpty())
        assertTrue(vm.uiState.value.sessions.isEmpty())
    }

    @Test
    fun homeViewModel_routesLocalToolWithoutBackendCallAndPersistsMemory() = runTest {
        val repo = FakeAssistantRepository()
        val tts = FakeTextToSpeechEngine()
        val speech = FakeSpeechEngine()
        val memory = InMemoryConversationMemoryStore()
        val executor = ToolExecutor(
            deviceInfoTool = DeviceInfoTool(object : DeviceInfoProvider {
                override fun getBatterySnapshot() = BatterySnapshot(74, false)
                override fun getNetworkTransport() = NetworkTransport.WIFI
                override fun getDeviceModelLabel() = "Moto G64"
                override fun getAndroidVersionLabel() = "Android 15"
                override fun getCurrentEpochMs() = 1_764_416_400_000L
            }),
            productivityTool = ProductivityTool(InMemoryNotesStore())
        )

        val vm = HomeViewModel(speech, tts, repo, executor, memory)
        vm.processAiQuery("What is my battery percentage?")
        advanceUntilIdle()

        // Local tool answered directly — ZERO backend API calls
        assertEquals(0, repo.queryCount)
        assertEquals("device-tool", vm.uiState.value.activeProvider)
        assertTrue(vm.uiState.value.lastEveResponse!!.contains("74%"))
        assertTrue(tts.lastSpokenText!!.contains("74%"))
        assertEquals(1, memory.loadSessions().size)
    }

    @Test
    fun usageViewModel_fetchesZeroCostTelemetryAndHandlesErrors() = runTest {
        val repo = FakeAssistantRepository()
        val vm = UsageViewModel(repo)

        vm.refresh()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertNull(state.errorMessage)
        val data = state.data
        assertNotNull(data)
        assertFalse(data!!.summary.costTrackingAvailable)
        assertTrue(data.summary.zeroCostModeEnabled)
        assertEquals(4, data.summary.totals.totalRequests)
        assertEquals(2, data.providers.size)

        repo.simulatedUsageResult = UsageResult.Error("Backend unreachable")
        vm.refresh()
        advanceUntilIdle()
        assertEquals("Backend unreachable", vm.uiState.value.errorMessage)
    }
}

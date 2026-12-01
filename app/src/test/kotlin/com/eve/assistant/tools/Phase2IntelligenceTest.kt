package com.eve.assistant.tools

import android.content.Context
import com.eve.assistant.calling.FakeCallManager
import com.eve.assistant.calling.FakeContactRepository
import com.eve.assistant.calling.PlaceCallResult
import com.eve.assistant.calling.model.ActiveCallState
import com.eve.assistant.calling.model.ContactEntry
import com.eve.assistant.calling.model.ContactNumber
import com.eve.assistant.data.local.AssistantLanguage
import com.eve.assistant.data.local.InMemoryAssistantPreferencesStore
import com.eve.assistant.data.local.ResponseStyle
import com.eve.assistant.data.local.SemanticMemory
import com.eve.assistant.data.local.SemanticMemoryStore
import com.eve.assistant.data.model.AssistantResult
import com.eve.assistant.data.model.InteractResponse
import com.eve.assistant.data.model.StructuredAction
import com.eve.assistant.data.model.TokenUsage
import com.eve.assistant.ui.home.FakeAssistantRepository
import com.eve.assistant.ui.home.FakeSpeechEngine
import com.eve.assistant.ui.home.FakeTextToSpeechEngine
import com.eve.assistant.ui.home.HomeViewModel
import com.eve.assistant.ui.settings.SettingsViewModel
import com.eve.assistant.ui.settings.VoicePersonality
import com.eve.assistant.wakeword.VoiceSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
import java.util.TimeZone
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class Phase2IntelligenceTest {

    private val testDispatcher = StandardTestDispatcher()

    private class InMemorySemanticStore : SemanticMemoryStore {
        private val items = mutableListOf<SemanticMemory>()
        override fun all(): List<SemanticMemory> = items.toList()
        override fun save(text: String): SemanticMemory {
            val m = SemanticMemory(UUID.randomUUID().toString(), text.trim())
            items.add(0, m)
            return m
        }
        override fun edit(id: String, text: String) {
            val idx = items.indexOfFirst { it.id == id }
            if (idx >= 0) items[idx] = items[idx].copy(text = text.trim())
        }
        override fun delete(id: String) { items.removeAll { it.id == id } }
        override fun clear() { items.clear() }
        override fun relevant(query: String, limit: Int): List<SemanticMemory> = items.take(limit)
        override fun exportText(): String = items.joinToString("\n") { "- ${it.text}" }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun naturalTimeParser_parsesClockAndTomorrowRemindersInsteadOfNotes() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val nowCal = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 2, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }

        // "Remind me to study at 7 PM" at 10 AM -> today 19:00
        val parsed7pm = NaturalTimeParser.parseReminder("remind me to study at 7 pm", nowCal.timeInMillis, tz)
        assertNotNull(parsed7pm)
        assertEquals("study", parsed7pm!!.text)
        val expected7pm = (nowCal.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 19) }.timeInMillis
        assertEquals(expected7pm, parsed7pm.atMillis)

        // Past time today (9 AM when it is 10 AM) rolls forward cleanly to tomorrow 9 AM
        val parsed9am = NaturalTimeParser.parseReminder("remind me to call mom at 9 am", nowCal.timeInMillis, tz)
        assertNotNull(parsed9am)
        assertEquals("call mom", parsed9am!!.text)
        val expectedTomorrow9am = (nowCal.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 9)
        }.timeInMillis
        assertEquals(expectedTomorrow9am, parsed9am.atMillis)

        // Explicit tomorrow
        val parsedTomorrow = NaturalTimeParser.parseReminder("remind me tomorrow at 8:30 pm to stretch", nowCal.timeInMillis, tz)
        assertNotNull(parsedTomorrow)
        assertEquals("stretch", parsedTomorrow!!.text)

        // IntentClassifier routes "Remind me to study at 7 PM" to ScheduleReminder, NOT SaveNote
        val intent = IntentClassifier().classify("Remind me to study at 7 PM")
        assertTrue("Expected ScheduleReminder, got $intent", intent is ToolIntent.ScheduleReminder)
        assertEquals("study", (intent as ToolIntent.ScheduleReminder).text)
    }

    @Test
    fun intentClassifier_supportsMemoryCommandsAndHindiPhrases() {
        val classifier = IntentClassifier()

        val memoryIntent = classifier.classify("Remember that I prefer short answers.")
        assertTrue(memoryIntent is ToolIntent.SaveMemory)
        assertEquals("I prefer short answers", (memoryIntent as ToolIntent.SaveMemory).content)

        val hindiCall = classifier.classify("Rahul ko call karo")
        assertTrue(hindiCall is ToolIntent.CallContact)
        assertEquals("rahul", (hindiCall as ToolIntent.CallContact).contactName)

        assertEquals(ToolIntent.GetBatteryStatus, classifier.classify("battery kitni hai"))
        assertEquals(ToolIntent.GetTimeDate, classifier.classify("samay kya hua hai"))
    }

    @Test
    fun conversationContextTracker_resolvesPronounFollowUpAcrossTurns() {
        val fakeContacts = FakeContactRepository().apply {
            addContact(
                ContactEntry(
                    id = "1",
                    displayName = "Rahul Sharma",
                    numbers = listOf(ContactNumber("9876543210", "Mobile"))
                )
            )
        }
        val fakeCallMgr = FakeCallManager()
        val executor = ToolExecutor(
            classifier = IntentClassifier(),
            callTool = CallTool(fakeCallMgr, fakeContacts)
        )

        // Turn 1: User searches contact
        val searchRes = executor.tryHandle("search contact Rahul")
        assertNotNull(searchRes)
        assertTrue(searchRes!!.spokenResponse.contains("Rahul Sharma"))

        // Turn 2: Follow-up pronoun "Call him" must resolve to Rahul and prompt confirmation
        val callPrompt = executor.tryHandle("Call him")
        assertNotNull(callPrompt)
        assertTrue(callPrompt!!.requiresConfirmation)
        assertTrue(callPrompt.spokenResponse.contains("Rahul Sharma"))
    }

    @Test
    fun toolExecutor_gatesStructuredActionsThroughAllowlistAndConfirmation() {
        val fakeContacts = FakeContactRepository().apply {
            addContact(
                ContactEntry(
                    id = "1",
                    displayName = "Rahul Sharma",
                    numbers = listOf(ContactNumber("9876543210", "Mobile"))
                )
            )
        }
        val fakeCallMgr = FakeCallManager()
        val memoryStore = InMemorySemanticStore()
        val executor = ToolExecutor(
            classifier = IntentClassifier(),
            callTool = CallTool(fakeCallMgr, fakeContacts),
            semanticMemoryStore = memoryStore
        )

        // Unregistered/arbitrary action must be rejected cleanly
        val unknown = executor.handleStructuredAction(
            StructuredAction(type = "exec_arbitrary_shell", params = mapOf("cmd" to "whoami"))
        )
        assertNull(unknown)

        // Memory save from AI requires confirmation first
        val memPrompt = executor.handleStructuredAction(
            StructuredAction(type = "save_memory", params = mapOf("content" to "Prefers concise Hindi replies"))
        )
        assertNotNull(memPrompt)
        assertTrue(memPrompt!!.requiresConfirmation)
        assertTrue(memoryStore.all().isEmpty())

        // User confirms
        val memConfirmed = executor.tryHandle("yes")
        assertNotNull(memConfirmed)
        assertEquals(1, memoryStore.all().size)
        assertEquals("Prefers concise Hindi replies", memoryStore.all().first().text)

        // Call action from AI also requires confirmation before placing call
        val callPrompt = executor.handleStructuredAction(
            StructuredAction(type = "call_contact", params = mapOf("contactName" to "Rahul"))
        )
        assertNotNull(callPrompt)
        assertTrue(callPrompt!!.requiresConfirmation)
        assertNull(fakeCallMgr.lastPlacedCallNumber)
    }

    @Test
    fun callTool_doesNotClaimSuccessPrematurelyWhenTelecomHasNotConfirmed() {
        val contacts = FakeContactRepository().apply {
            addContact(ContactEntry("1", displayName = "Rahul", numbers = listOf(ContactNumber("9876543210"))))
        }
        val unconfirmedCallManager = object : com.eve.assistant.calling.CallManager {
            private val _state = MutableStateFlow(ActiveCallState())
            override val activeCallState: StateFlow<ActiveCallState> = _state
            override fun isDefaultDialer(): Boolean = false
            override fun hasCallPermission(): Boolean = true
            override fun isEmergencyNumber(number: String): Boolean = false
            override fun placeCall(phoneNumber: String, contactName: String?): PlaceCallResult =
                PlaceCallResult.Success(phoneNumber, contactName, confirmedByTelecom = false)
            override fun openDialer(phoneNumber: String?) {}
            override fun answerCall(): Boolean = false
            override fun rejectCall(): Boolean = false
            override fun hangUp(): Boolean = false
            override fun setMuted(muted: Boolean): Boolean = false
            override fun setSpeakerOn(speakerOn: Boolean): Boolean = false
            override fun getLastOutgoingNumber(): String? = null
        }

        val executor = ToolExecutor(callTool = CallTool(unconfirmedCallManager, contacts))
        executor.tryHandle("call Rahul")
        val result = executor.tryHandle("yes")
        assertNotNull(result)
        assertTrue(result!!.spokenResponse.contains("Requested Android to call Rahul"))
        assertFalse(result.spokenResponse.contains("Calling Rahul now"))
    }

    @Test
    fun settingsAndHomeViewModel_sharePreferencesAndSyncVoiceLanguageAndStyle() = runTest {
        val sharedPrefs = InMemoryAssistantPreferencesStore()
        val settingsTts = FakeTextToSpeechEngine()
        val homeTts = FakeTextToSpeechEngine()
        val homeSpeech = FakeSpeechEngine()
        val fakeRepo = FakeAssistantRepository()

        val settingsVm = SettingsViewModel(ttsManager = settingsTts, preferencesStore = sharedPrefs)
        val homeVm = HomeViewModel(
            speechManager = homeSpeech,
            ttsManager = homeTts,
            assistantRepository = fakeRepo,
            preferencesStore = sharedPrefs
        )
        advanceUntilIdle()

        // Change voice, rate, pitch, language, and style in SettingsViewModel
        settingsVm.selectVoice(VoicePersonality.AURA)
        settingsVm.setSpeechRate(1.35f)
        settingsVm.setPitchMultiplier(1.1f)
        settingsVm.selectLanguage(AssistantLanguage.HINDI)
        settingsVm.selectResponseStyle(ResponseStyle.DETAILED)
        advanceUntilIdle()

        // HomeViewModel's TTS engine must reflect those exact settings immediately
        assertEquals(VoicePersonality.AURA, homeTts.selectedPersonality)
        assertEquals(1.35f, homeTts.currentRate, 0.01f)
        assertEquals(1.1f, homeTts.currentPitch, 0.01f)
        assertEquals("hi-IN", homeTts.currentLanguageTag)

        // Starting voice interaction must pass Hindi tag to SpeechEngine
        homeVm.onMicClicked(hasPermission = true)
        assertEquals("hi-IN", homeSpeech.lastLanguage)

        // AI interaction must pass language="hi" and responseStyle="detailed", and apply returned action
        fakeRepo.simulatedResult = AssistantResult.Success(
            InteractResponse(
                text = "Here is a summary.",
                provider = "groq",
                model = "qwen/qwen3.8-27b",
                latencyMs = 120,
                fallbackCount = 0,
                fallbackHistory = emptyList(),
                tokens = TokenUsage(10, 12, 22, false),
                conversationSummary = "User greeted EVE in Hindi."
            )
        )
        homeVm.processAiQuery("Samjhao")
        advanceUntilIdle()

        assertEquals("detailed", fakeRepo.lastResponseStyle)
        assertEquals("hi", fakeRepo.lastLanguage)

        // Next turn sends rolling summary back to backend
        homeVm.processAiQuery("Aur batao")
        advanceUntilIdle()
        assertEquals("User greeted EVE in Hindi.", fakeRepo.lastSummary)
    }

    @Test
    fun voiceSessionManager_stopCancelsCleanlyWithoutThrowing() {
        val manager = VoiceSessionManager(
            context = object : android.content.ContextWrapper(null) {},
            onWakeWordDetected = {}
        )
        manager.start()
        manager.stop()
        // Calling onInteractionComplete after stop must be a safe no-op
        manager.onInteractionComplete()
    }
}

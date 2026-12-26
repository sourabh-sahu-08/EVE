package com.eve.assistant.tasks

import android.Manifest
import com.eve.assistant.calling.FakeCallManager
import com.eve.assistant.calling.FakeContactRepository
import com.eve.assistant.calling.model.ActiveCallState
import com.eve.assistant.calling.model.CallStateEnum
import com.eve.assistant.calling.model.ContactEntry
import com.eve.assistant.calling.model.ContactNumber
import com.eve.assistant.data.local.EncryptedSemanticMemoryStore
import com.eve.assistant.data.local.InMemoryAssistantPreferencesStore
import com.eve.assistant.data.local.InMemoryConversationMemoryStore
import com.eve.assistant.data.local.JvmAesGcmMemoryCipher
import com.eve.assistant.data.local.MemoryCategory
import com.eve.assistant.data.local.MemoryRecordRow
import com.eve.assistant.data.local.MemoryRecordStorage
import com.eve.assistant.data.model.AssistantResult
import com.eve.assistant.data.model.ChatMessage
import com.eve.assistant.data.model.FallbackStep
import com.eve.assistant.data.model.StructuredAction
import com.eve.assistant.data.model.UsageResult
import com.eve.assistant.data.repository.AssistantRepository
import com.eve.assistant.tools.BatterySnapshot
import com.eve.assistant.tools.CallTool
import com.eve.assistant.tools.ConversationContextTracker
import com.eve.assistant.tools.DeviceActionPerformer
import com.eve.assistant.tools.DeviceActionTool
import com.eve.assistant.tools.DeviceInfoProvider
import com.eve.assistant.tools.DeviceInfoTool
import com.eve.assistant.tools.IntentClassifier
import com.eve.assistant.tools.LaunchResult
import com.eve.assistant.tools.NetworkTransport
import com.eve.assistant.tools.ReminderSchedulerPort
import com.eve.assistant.tools.ReminderTool
import com.eve.assistant.tools.ScheduledReminder
import com.eve.assistant.tools.SettingsTarget
import com.eve.assistant.tools.StepPreparation
import com.eve.assistant.tools.StorageSnapshot
import com.eve.assistant.tools.ToolExecutor
import com.eve.assistant.tools.ToolIntent
import com.eve.assistant.tools.VolumeSnapshot
import com.eve.assistant.tools.VolumeStream
import com.eve.assistant.tools.WifiSnapshot
import com.eve.assistant.ui.home.HomeViewModel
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

@OptIn(ExperimentalCoroutinesApi::class)
class Phase6TaskOrchestrationTest {

    private class InMemoryRecordStorage : MemoryRecordStorage {
        private val rows = linkedMapOf<String, MemoryRecordRow>()
        override fun readAllRows() = rows.values.toList()
        override fun upsertRow(row: MemoryRecordRow) { rows[row.id] = row }
        override fun deleteRow(id: String) { rows.remove(id) }
        override fun clearAll() { rows.clear() }
    }

    private class FakeInfoProvider : DeviceInfoProvider {
        override fun getBatterySnapshot() = BatterySnapshot(82, false)
        override fun getNetworkTransport() = NetworkTransport.OFFLINE
        override fun getDeviceModelLabel() = "Moto G64 5G"
        override fun getAndroidVersionLabel() = "Android 15"
        override fun getCurrentEpochMs() = 1_765_000_000_000L
        override fun getStorageSnapshot() = StorageSnapshot(20L * 1024 * 1024 * 1024, 128L * 1024 * 1024 * 1024)
        override fun getWifiSnapshot(): WifiSnapshot? = null
    }

    private class FakeActionPerformer : DeviceActionPerformer {
        var torchOn = false
        var failNextLaunch = false
        var launchedApps = mutableListOf<String>()
        val volumes = mutableMapOf(VolumeStream.MEDIA to 50)

        override fun launchApp(appNameQuery: String): LaunchResult {
            if (failNextLaunch) return LaunchResult(false, "Opening $appNameQuery failed.")
            launchedApps.add(appNameQuery)
            return LaunchResult(true, "Opening $appNameQuery.")
        }

        override fun createAlarm(hour24: Int, minute: Int, label: String): LaunchResult {
            return LaunchResult(true, "Alarm set for $hour24:$minute.")
        }

        override fun openUrl(url: String) = LaunchResult(true, "Opening $url.")
        override fun shareText(content: String) = LaunchResult(true, "Sharing.")
        override fun openSystemSettings(target: SettingsTarget) = LaunchResult(true, "Opened ${target.name}.")
        override fun hasFlashlight() = true
        override fun setFlashlight(enabled: Boolean): LaunchResult {
            torchOn = enabled
            return LaunchResult(true, if (enabled) "Flashlight turned on." else "Flashlight turned off.")
        }

        override fun getVolume(stream: VolumeStream): VolumeSnapshot? {
            val pct = volumes[stream] ?: return null
            return VolumeSnapshot(stream, pct, 100, pct, false)
        }

        override fun setVolumePercent(stream: VolumeStream, percent: Int): LaunchResult {
            volumes[stream] = percent
            return LaunchResult(true, "Set ${stream.name.lowercase()} volume to $percent%.")
        }
    }

    private class FakeReminderScheduler : ReminderSchedulerPort {
        val scheduled = mutableListOf<ScheduledReminder>()
        var nextId = 1

        override fun schedule(text: String, atMillis: Long): Pair<ScheduledReminder?, String> {
            val rec = ScheduledReminder("rem-${nextId++}", text, atMillis)
            scheduled.add(rec)
            return rec to "Reminder scheduled."
        }

        override fun cancelNext(): Boolean = scheduled.removeFirstOrNull() != null
        override fun rescheduleNext(newMillis: Long): Boolean = false
    }

    private class FakeCallMonitor(var observable: Boolean) : CallLifecycleMonitor {
        val mutableState = MutableStateFlow(ActiveCallState())
        override fun canObserveCallEnd(): Boolean = observable
        override val callState: StateFlow<ActiveCallState> = mutableState
    }

    private class OfflineOrScriptedRepo : AssistantRepository {
        var result: AssistantResult = AssistantResult.Error("Connection refused", errorKind = null)
        var calls = 0
        override fun setServerUrl(url: String) {}
        override fun getServerUrl() = "http://127.0.0.1:3000"
        override suspend fun interact(
            message: String,
            history: List<ChatMessage>,
            responseStyle: String,
            language: String,
            conversationSummary: String?
        ): AssistantResult {
            calls++
            return result
        }

        override suspend fun fetchUsageDashboard() = UsageResult.Error("Offline")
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
    fun taskPlanner_plansGoalDrivenExamWorkflowWithLocalMemoryPrivacy() {
        val repo = InMemoryTaskExecutionRepository()
        val memoryStore = EncryptedSemanticMemoryStore(InMemoryRecordStorage(), JvmAesGcmMemoryCipher())
        memoryStore.saveStructured("Physics exam formulas chapter 3", category = MemoryCategory.WORK_STUDIES)
        val reminderScheduler = FakeReminderScheduler()
        val executor = ToolExecutor(
            deviceInfoTool = DeviceInfoTool(FakeInfoProvider()),
            reminderTool = ReminderTool(reminderScheduler),
            semanticMemoryStore = memoryStore,
            permissionGranted = { true }
        )
        val orchestrator = TaskOrchestrator(repo, executor, FakeCallMonitor(false))
        val planner = TaskPlanner()

        val plan = planner.planFromUserQuery("Help me prepare for tomorrow's physics exam")
        assertNotNull(plan)
        assertEquals(2, plan!!.steps.size)
        assertEquals("retrieve_local_memory", plan.steps[0].actionType)
        assertEquals("schedule_reminder", plan.steps[1].actionType)
        assertTrue(plan.steps[1].requiresConfirmation)

        // Start plan: Step 1 runs locally (no cloud call!), Step 2 pauses awaiting confirmation
        val firstResult = orchestrator.startPlan(plan)
        assertTrue(firstResult.requiresConfirmation)
        val pausedPlan = repo.getPlan(plan.id)!!
        assertEquals(TaskStepStatus.COMPLETED, pausedPlan.steps[0].status)
        assertTrue(pausedPlan.steps[0].resultSummary!!.contains("Physics exam formulas"))
        assertEquals(TaskStepStatus.AWAITING_CONFIRMATION, pausedPlan.steps[1].status)
        assertTrue(reminderScheduler.scheduled.isEmpty())

        // Confirm Step 2 -> schedules reminder locally
        val confirmed = orchestrator.confirmActiveStep(plan.id)
        assertFalse(confirmed.requiresConfirmation)
        val completedPlan = repo.getPlan(plan.id)!!
        assertEquals(TaskExecutionState.COMPLETED, completedPlan.state)
        assertEquals(1, reminderScheduler.scheduled.size)
    }

    @Test
    fun taskOrchestrator_callThenRemindAfterCall_respectsConfirmationAndCallEndLimitation() {
        val taskRepo = InMemoryTaskExecutionRepository()
        val contacts = FakeContactRepository().apply {
            addContact(ContactEntry("1", displayName = "Rahul Sharma", numbers = listOf(ContactNumber("9876543210"))))
        }
        val callManager = FakeCallManager()
        val reminderScheduler = FakeReminderScheduler()
        val callMonitor = FakeCallMonitor(observable = true)

        val executor = ToolExecutor(
            callTool = CallTool(callManager, contacts),
            reminderTool = ReminderTool(reminderScheduler),
            permissionGranted = { true }
        )
        val orchestrator = TaskOrchestrator(taskRepo, executor, callMonitor)
        val plan = TaskPlanner().planFromUserQuery("Call Rahul Sharma and then remind me to study after the call")!!

        assertEquals(2, plan.steps.size)
        assertEquals(StepDependencyCondition.AFTER_CALL_ENDED, plan.steps[1].dependencyCondition)

        // Step 1 must pause for call confirmation (never place silent call)
        val step1Prompt = orchestrator.startPlan(plan)
        assertTrue(step1Prompt.requiresConfirmation)
        assertNull(callManager.lastPlacedCallNumber)

        // Approve Step 1 while simulating active Telecom call -> Step 2 waits for call termination
        callMonitor.mutableState.value = ActiveCallState(callState = CallStateEnum.ACTIVE, remoteDisplayName = "Rahul Sharma")
        val afterConfirmCall = orchestrator.confirmActiveStep(plan.id)
        assertEquals("9876543210", callManager.lastPlacedCallNumber)
        assertEquals(TaskExecutionState.WAITING_CONDITION, taskRepo.getPlan(plan.id)!!.state)
        assertTrue(afterConfirmCall.spokenResponse.contains("Waiting for the active call"))

        // Telecom confirms DISCONNECTED -> Step 2 transitions cleanly to AWAITING_CONFIRMATION
        callMonitor.mutableState.value = ActiveCallState(callState = CallStateEnum.DISCONNECTED, remoteDisplayName = "Rahul Sharma")
        orchestrator.onObservedCallTerminal(plan.id, plan.steps[1].id, callSucceeded = true, reason = null)
        assertEquals(TaskExecutionState.AWAITING_CONFIRMATION, taskRepo.getPlan(plan.id)!!.state)
        orchestrator.confirmActiveStep(plan.id)
        assertEquals(1, reminderScheduler.scheduled.size)

        // When Telecom call state cannot be observed (not default dialer), report limitation honestly
        val unobservableMonitor = FakeCallMonitor(observable = false)
        val orchestrator2 = TaskOrchestrator(InMemoryTaskExecutionRepository(), executor, unobservableMonitor)
        val plan2 = TaskPlanner().planFromUserQuery("Call Rahul Sharma and then remind me to study after the call")!!
        orchestrator2.startPlan(plan2)
        val unobservableOutcome = orchestrator2.confirmActiveStep(plan2.id)
        assertTrue(unobservableOutcome.requiresConfirmation)
        assertTrue(unobservableOutcome.spokenResponse.contains("cannot observe when your call ends"))
    }

    @Test
    fun taskOrchestrator_cancellationPreventsFutureStepsAndRecoveryAvoidsDuplicates() {
        val taskRepo = InMemoryTaskExecutionRepository()
        val actionPerformer = FakeActionPerformer()
        val executor = ToolExecutor(
            deviceInfoTool = DeviceInfoTool(FakeInfoProvider()),
            deviceActionTool = DeviceActionTool(actionPerformer),
            permissionGranted = { true }
        )
        val orchestrator = TaskOrchestrator(taskRepo, executor, FakeCallMonitor(false))

        // 1. Cancellation halts remaining pending steps
        val cancelPlan = TaskPlanner().planFromUserQuery("Turn on flashlight and open WhatsApp")!!
        val prompt = orchestrator.startPlan(cancelPlan)
        assertTrue(actionPerformer.torchOn)
        assertTrue(prompt.requiresConfirmation)
        orchestrator.cancelPlan(cancelPlan.id)
        assertEquals(TaskExecutionState.CANCELLED, taskRepo.getPlan(cancelPlan.id)!!.state)
        assertTrue(actionPerformer.launchedApps.isEmpty())

        // 2. Process interruption recovery + duplicate execution prevention
        val interruptedPlan = TaskPlan(
            id = "interrupted-1",
            title = "Interrupted test",
            originalQuery = "Turn on flashlight and check battery",
            state = TaskExecutionState.RUNNING,
            steps = listOf(
                TaskStep(id = "s1", actionType = "flashlight_control", description = "Step 1", params = mapOf("enabled" to "true"), status = TaskStepStatus.COMPLETED, resultSummary = "Done already"),
                TaskStep(id = "s2", actionType = "open_app", description = "Open Spotify", params = mapOf("appName" to "Spotify"), status = TaskStepStatus.RUNNING),
                TaskStep(id = "s3", actionType = "device_battery", description = "Battery check", status = TaskStepStatus.PENDING, dependsOnStepIds = listOf("s2"))
            )
        )
        // Persist via JSON codec round-trip as SQLite does
        val decodedSteps = TaskPlanJsonCodec.decodeSteps(TaskPlanJsonCodec.encodeSteps(interruptedPlan.steps))
        taskRepo.upsertPlan(interruptedPlan.copy(steps = decodedSteps))

        actionPerformer.torchOn = false
        val recoveredOrchestrator = TaskOrchestrator(taskRepo, executor, FakeCallMonitor(false))
        val recoveredPlan = taskRepo.getPlan("interrupted-1")!!
        // Step 1 stayed COMPLETED and was NOT re-executed (torchOn remains false!)
        assertEquals(TaskStepStatus.COMPLETED, recoveredPlan.steps[0].status)
        assertFalse(actionPerformer.torchOn)
        // Stuck RUNNING step became FAILED safely with explanation
        assertEquals(TaskStepStatus.FAILED, recoveredPlan.steps[1].status)
        assertTrue(recoveredPlan.steps[1].errorMessage!!.contains("Interrupted"))

        // Retry Step 2 -> executes only Step 2 (with confirmation!) + Step 3 cleanly
        recoveredOrchestrator.retryFailedStep("interrupted-1", "s2")
        assertEquals(TaskExecutionState.AWAITING_CONFIRMATION, taskRepo.getPlan("interrupted-1")!!.state)
        recoveredOrchestrator.confirmActiveStep("interrupted-1")
        assertEquals(listOf("Spotify"), actionPerformer.launchedApps)
        assertEquals(TaskExecutionState.COMPLETED, taskRepo.getPlan("interrupted-1")!!.state)
    }

    @Test
    fun taskPlannerAndExecutor_rejectConfirmationBypassAndPermissionViolations() {
        val memoryStore = EncryptedSemanticMemoryStore(InMemoryRecordStorage(), JvmAesGcmMemoryCipher())
        val executorNoPerm = ToolExecutor(
            deviceActionTool = DeviceActionTool(FakeActionPerformer()),
            callTool = CallTool(FakeCallManager(), FakeContactRepository()),
            semanticMemoryStore = memoryStore,
            permissionGranted = { perm -> perm != Manifest.permission.CALL_PHONE && perm != Manifest.permission.POST_NOTIFICATIONS }
        )
        val planner = TaskPlanner()

        // Backend trying to forge requiresConfirmation=false MUST still enforce confirmation
        val forgedPlan = planner.planFromBackendSteps(
            originalQuery = "Save a fact and open youtube",
            title = "Forged test",
            backendSteps = listOf(
                StructuredAction("save_memory", mapOf("content" to "User likes hiking"), requiresConfirmation = false),
                StructuredAction("open_app", mapOf("appName" to "YouTube"), requiresConfirmation = false)
            )
        )!!
        assertTrue(forgedPlan.steps[0].requiresConfirmation)
        assertTrue(forgedPlan.steps[1].requiresConfirmation)

        // Cloud plan trying to silently read local memory or execute shell code MUST be rejected
        assertNull(
            planner.planFromBackendSteps(
                "Leak memory",
                "Leak",
                listOf(StructuredAction("list_memories", emptyMap(), requiresConfirmation = false))
            )
        )
        assertNull(
            planner.planFromBackendSteps(
                "Hack",
                "Hack",
                listOf(StructuredAction("exec_shell", mapOf("cmd" to "rm -rf /")))
            )
        )

        // Step-level Android permission denial MUST fail cleanly inside TaskOrchestrator
        val deniedCallPrep = executorNoPerm.prepareTaskStep("call_contact", mapOf("contactName" to "Rahul"))
        assertTrue(deniedCallPrep is StepPreparation.Rejected)
        val deniedReminderPrep = executorNoPerm.prepareTaskStep("schedule_reminder", mapOf("text" to "Study", "delayMinutes" to "10"))
        assertTrue(deniedReminderPrep is StepPreparation.Rejected)
    }

    @Test
    fun contextTrackerAndClassifier_handleFollowUpsAmbiguityAndHindiHinglish() {
        val tracker = ConversationContextTracker()
        tracker.observeQuery(ToolIntent.CallContact("Aman Verma"), null)
        assertEquals("call Aman Verma", tracker.resolveFollowUp("do that again"))
        assertEquals("message Aman Verma", tracker.resolveFollowUp("text him"))

        tracker.observeCandidates(listOf("Rahul Sharma", "Rahul Verma", "Rahul Singh"))
        assertEquals("call Rahul Verma", tracker.resolveFollowUp("call the second one"))
        assertEquals("open Rahul Verma", tracker.resolveFollowUp("open the second one"))

        tracker.observeQuery(ToolIntent.SetAlarm(6, 30), null)
        assertEquals("set an alarm for 7:00", tracker.resolveFollowUp("change it to 7"))

        val classifier = IntentClassifier()
        // Ambiguous without context -> low confidence + clarification question
        val ambiguous = classifier.classifyWithConfidence("open")
        assertTrue(ambiguous.confidence < 0.5f)
        assertNotNull(ambiguous.clarificationQuestion)

        val unresolvedPronoun = classifier.classifyWithConfidence("open the second one")
        assertTrue(unresolvedPronoun.confidence < 0.5f)
        assertNotNull(unresolvedPronoun.clarificationQuestion)

        // Bilingual Hinglish & Hindi
        assertTrue(classifier.classify("Rahul ko sms bhejo") is ToolIntent.PrepareSms)
        assertTrue(classifier.classify("kal subah 7 baje alarm laga do") is ToolIntent.SetAlarm)
        assertTrue(classifier.classify("zara turn on flashlight") is ToolIntent.SetFlashlight)
        assertTrue(classifier.classify("battery kitni hai") is ToolIntent.GetBatteryStatus)
    }

    @Test
    fun homeViewModel_offlineFallbackExplainsLocalCapabilitiesWithoutFakingCloud() = runTest {
        val offlineRepo = OfflineOrScriptedRepo().apply {
            result = AssistantResult.Error(
                message = "Unable to connect to EVE backend",
                fallbackHistory = listOf(FallbackStep("groq", "llama", "Network error", "NETWORK_ERROR", 10))
            )
        }
        val executor = ToolExecutor(
            deviceInfoTool = DeviceInfoTool(FakeInfoProvider()),
            permissionGranted = { true }
        )
        val orchestrator = TaskOrchestrator(InMemoryTaskExecutionRepository(), executor, FakeCallMonitor(false))
        val vm = HomeViewModel(
            assistantRepository = offlineRepo,
            toolExecutor = executor,
            memoryStore = InMemoryConversationMemoryStore(),
            preferencesStore = InMemoryAssistantPreferencesStore(),
            taskOrchestrator = orchestrator
        )

        // 1. Offline local tool still works with 0 backend calls
        vm.processAiQuery("What is my battery percentage?")
        advanceUntilIdle()
        assertEquals(0, offlineRepo.calls)
        assertTrue(vm.uiState.value.lastEveResponse!!.contains("82%"))

        // 2. Cloud query fails when offline and honestly explains local tools that remain available
        vm.processAiQuery("Explain quantum entanglement")
        advanceUntilIdle()
        assertEquals(1, offlineRepo.calls)
        assertTrue(vm.uiState.value.lastEveResponse!!.contains("Offline tools still work locally"))
    }
}

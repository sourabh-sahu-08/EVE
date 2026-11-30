package com.eve.assistant.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ToolExecutorTest {

    private class FakeDeviceInfoProvider : DeviceInfoProvider {
        var battery: BatterySnapshot? = BatterySnapshot(82, true)
        var transport: NetworkTransport = NetworkTransport.WIFI
        var networkReadCount = 0
        override fun getBatterySnapshot(): BatterySnapshot? = battery
        override fun getNetworkTransport(): NetworkTransport {
            networkReadCount++
            return transport
        }
        override fun getDeviceModelLabel(): String = "Motorola moto g64 5G"
        override fun getAndroidVersionLabel(): String = "Android 15 (API 35)"
        override fun getCurrentEpochMs(): Long = 1_764_416_400_000L // Deterministic UTC timestamp
    }

    private class FakeActionPerformer : DeviceActionPerformer {
        var launchedApp: String? = null
        var alarmHour: Int? = null
        var alarmMinute: Int? = null
        var openedUrl: String? = null
        var openedSettings: SettingsTarget? = null
        var sharedContent: String? = null

        override fun launchApp(appNameQuery: String): LaunchResult {
            launchedApp = appNameQuery
            return LaunchResult(true, "Opening $appNameQuery.")
        }

        override fun createAlarm(hour24: Int, minute: Int, label: String): LaunchResult {
            alarmHour = hour24
            alarmMinute = minute
            return LaunchResult(true, "Opening your clock app to set an alarm.")
        }

        override fun openUrl(url: String): LaunchResult {
            openedUrl = url
            return LaunchResult(true, "Opening $url.")
        }

        override fun openSystemSettings(target: SettingsTarget): LaunchResult {
            openedSettings = target
            return LaunchResult(true, "Opening $target settings.")
        }

        override fun shareText(content: String): LaunchResult {
            sharedContent = content
            return LaunchResult(true, "Opening share sheet.")
        }
    }

    private lateinit var infoProvider: FakeDeviceInfoProvider
    private lateinit var actionPerformer: FakeActionPerformer
    private lateinit var notesStore: InMemoryNotesStore
    private lateinit var executor: ToolExecutor

    @Before
    fun setUp() {
        infoProvider = FakeDeviceInfoProvider()
        actionPerformer = FakeActionPerformer()
        notesStore = InMemoryNotesStore()
        executor = ToolExecutor(
            classifier = IntentClassifier(),
            deviceInfoTool = DeviceInfoTool(infoProvider),
            deviceActionTool = DeviceActionTool(actionPerformer),
            productivityTool = ProductivityTool(notesStore)
        )
    }

    @Test
    fun classifier_routesConceptualQuestionsToGeneralChat() {
        val classifier = IntentClassifier()
        assertEquals(ToolIntent.GeneralChat, classifier.classify("How do lithium batteries work?"))
        assertEquals(ToolIntent.GeneralChat, classifier.classify("What is open source software?"))
        assertEquals(ToolIntent.GeneralChat, classifier.classify("Tell me a story about time travel"))
        assertEquals(ToolIntent.GeneralChat, classifier.classify("Yes", hasPendingConfirmation = false))
    }

    @Test
    fun classifier_buildsScheduledReminderCommands() {
        val schedule = IntentClassifier().classify("remind me to take medicine in 20 minutes") as ToolIntent.ScheduleReminder
        assertEquals("take medicine", schedule.text)
        assertTrue(schedule.atMillis > System.currentTimeMillis())
        assertEquals(ToolIntent.CancelNextReminder, IntentClassifier().classify("cancel my next reminder"))
        assertTrue(IntentClassifier().classify("reschedule my next reminder in 2 hours") is ToolIntent.RescheduleNextReminder)
    }

    @Test
    fun deviceInfoTools_returnAccurateTelemetryWithoutConfirmation() {
        val batteryRes = executor.tryHandle("What is my battery level?")
        assertNotNull(batteryRes)
        assertTrue(batteryRes!!.handled)
        assertFalse(batteryRes.requiresConfirmation)
        assertTrue(batteryRes.spokenResponse.contains("82%"))
        assertTrue(batteryRes.spokenResponse.contains("charging"))

        infoProvider.transport = NetworkTransport.CELLULAR
        val netRes = executor.tryHandle("Am I online?")
        assertNotNull(netRes)
        assertTrue(netRes!!.spokenResponse.contains("cellular"))

        val modelRes = executor.tryHandle("What phone is this?")
        assertNotNull(modelRes)
        assertTrue(modelRes!!.spokenResponse.contains("Motorola moto g64 5G"))
        assertTrue(modelRes.spokenResponse.contains("Android 15"))
    }

    @Test
    fun externalAction_requiresConfirmationBeforeExecution() {
        val prompt = executor.tryHandle("Open Chrome")
        assertNotNull(prompt)
        assertTrue(prompt!!.requiresConfirmation)
        assertTrue(prompt.spokenResponse.contains("Chrome"))
        assertNull(actionPerformer.launchedApp) // Must NOT launch before user confirms
        assertTrue(executor.hasPendingConfirmation())

        val confirmRes = executor.tryHandle("Yes")
        assertNotNull(confirmRes)
        assertFalse(confirmRes!!.requiresConfirmation)
        assertEquals("Chrome", actionPerformer.launchedApp)
        assertFalse(executor.hasPendingConfirmation())
    }

    @Test
    fun externalAction_cancellationAbortsCleanly() {
        val prompt = executor.tryHandle("Set an alarm for 6:30 pm")
        assertNotNull(prompt)
        assertTrue(prompt!!.requiresConfirmation)
        assertTrue(prompt.spokenResponse.contains("6:30 PM"))

        val cancelRes = executor.tryHandle("No")
        assertNotNull(cancelRes)
        assertTrue(cancelRes!!.spokenResponse.contains("cancelled"))
        assertNull(actionPerformer.alarmHour)
        assertFalse(executor.hasPendingConfirmation())
    }

    @Test
    fun unrelatedQuery_clearsPendingConfirmationAndDelegatesToAi() {
        executor.tryHandle("Open Wi-Fi settings")
        assertTrue(executor.hasPendingConfirmation())

        val fallback = executor.tryHandle("Explain general relativity")
        assertNull(fallback) // Handed back to Phase 3 AI pipeline
        assertFalse(executor.hasPendingConfirmation())
        assertNull(actionPerformer.openedSettings)
    }

    @Test
    fun alarmAndWebsiteParsing_executesAfterConfirm() {
        executor.tryHandle("Wake me up at 7:15 am")
        executor.tryHandle("Confirm")
        assertEquals(7, actionPerformer.alarmHour)
        assertEquals(15, actionPerformer.alarmMinute)

        executor.tryHandle("Open github.com")
        executor.tryHandle("Go ahead")
        assertEquals("https://github.com", actionPerformer.openedUrl)
    }

    @Test
    fun productivityTool_savesListsAndClearsNotes() {
        val save1 = executor.tryHandle("Remember to buy coffee beans")
        assertTrue(save1!!.spokenResponse.contains("buy coffee beans"))

        val list1 = executor.tryHandle("What are my notes?")
        assertTrue(list1!!.spokenResponse.contains("1 saved note"))
        assertTrue(list1.spokenResponse.contains("buy coffee beans"))

        val clear = executor.tryHandle("Clear my notes")
        assertTrue(clear!!.requiresConfirmation)
        assertTrue(clear.spokenResponse.contains("permanently clear"))

        val stillThere = executor.tryHandle("Read my notes")
        assertTrue(stillThere!!.spokenResponse.contains("1 saved note"))

        executor.tryHandle("Clear my notes")
        val confirmed = executor.tryHandle("Yes")
        assertTrue(confirmed!!.spokenResponse.contains("cleared"))

        val list2 = executor.tryHandle("Read my notes")
        assertTrue(list2!!.spokenResponse.contains("no saved notes"))
    }

    @Test
    fun toolRegistry_listsAllCapabilities() {
        assertTrue(ToolRegistry.capabilities.any { it.id == "open_app" && it.requiresConfirmation })
        assertTrue(ToolRegistry.capabilities.any { it.id == "device_battery" && !it.requiresConfirmation })
        assertTrue(ToolRegistry.capabilities.any { it.id == "share_text" && it.requiresConfirmation })
        assertTrue(ToolRegistry.capabilities.any { it.id == "device_connectivity" && it.requiredPermissions.contains(android.Manifest.permission.ACCESS_NETWORK_STATE) })
    }

    @Test
    fun deviceTool_doesNotReadNetworkStateWithoutDeclaredPermission() {
        val deniedExecutor = ToolExecutor(
            deviceInfoTool = DeviceInfoTool(infoProvider),
            permissionGranted = { false }
        )

        val result = deniedExecutor.tryHandle("Am I online?")

        assertNotNull(result)
        assertTrue(result!!.spokenResponse.contains("required Android permission"))
        assertEquals(0, infoProvider.networkReadCount)
    }
}

package com.eve.assistant.tools

import android.Manifest
import com.eve.assistant.calling.FakeContactRepository
import com.eve.assistant.calling.model.ContactEntry
import com.eve.assistant.calling.model.ContactNumber
import com.eve.assistant.notifications.NotificationAssistantStore
import com.eve.assistant.notifications.NotificationFilterPreferences
import com.eve.assistant.notifications.NotificationItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class Phase4CapabilitiesTest {

    private class FakePhase4InfoProvider : DeviceInfoProvider {
        var storage: StorageSnapshot? = StorageSnapshot(
            availableBytes = 42L * 1024L * 1024L * 1024L,
            totalBytes = 128L * 1024L * 1024L * 1024L
        )
        var wifi: WifiSnapshot? = WifiSnapshot(isEnabled = true, isConnected = true)
        var transport: NetworkTransport = NetworkTransport.WIFI

        override fun getBatterySnapshot() = BatterySnapshot(78, false, isPowerSaveMode = true)
        override fun getNetworkTransport() = transport
        override fun getDeviceModelLabel() = "Motorola moto g64 5G"
        override fun getAndroidVersionLabel() = "Android 15 (API 35)"
        override fun getCurrentEpochMs() = 1_764_416_400_000L
        override fun getStorageSnapshot() = storage
        override fun getWifiSnapshot() = wifi
    }

    private class FakePhase4ActionPerformer : DeviceActionPerformer {
        var torchAvailable = true
        var torchState = false
        var dndBlockedStreams = mutableSetOf<VolumeStream>()
        val volumeMap = mutableMapOf(
            VolumeStream.MEDIA to 50,
            VolumeStream.RING to 70,
            VolumeStream.ALARM to 80,
            VolumeStream.NOTIFICATION to 60
        )
        var lastOpenedSettings: SettingsTarget? = null
        var simulateSettingsFallbackMessage: String? = null

        override fun launchApp(appNameQuery: String) = LaunchResult(true, "Opening $appNameQuery.")
        override fun createAlarm(hour24: Int, minute: Int, label: String) = LaunchResult(true, "Alarm set.")
        override fun openUrl(url: String) = LaunchResult(true, "Opening $url.")
        override fun shareText(content: String) = LaunchResult(true, "Sharing.")

        override fun openSystemSettings(target: SettingsTarget): LaunchResult {
            lastOpenedSettings = target
            val fallback = simulateSettingsFallbackMessage
            if (fallback != null) return LaunchResult(true, fallback)
            return LaunchResult(true, "Opening ${AndroidDeviceActionPerformer.targetLabel(target)}.")
        }

        override fun hasFlashlight(): Boolean = torchAvailable

        override fun setFlashlight(enabled: Boolean): LaunchResult {
            if (!torchAvailable) return LaunchResult(false, "No camera flashlight was found on this device.")
            torchState = enabled
            return LaunchResult(true, if (enabled) "Flashlight turned on." else "Flashlight turned off.")
        }

        override fun getVolume(stream: VolumeStream): VolumeSnapshot? {
            val pct = volumeMap[stream] ?: return null
            return VolumeSnapshot(stream, pct, 100, pct, stream in dndBlockedStreams)
        }

        override fun setVolumePercent(stream: VolumeStream, percent: Int): LaunchResult {
            if (percent !in 0..100) return LaunchResult(false, "Please choose a volume percentage between 0 and 100.")
            if (stream in dndBlockedStreams) {
                return LaunchResult(false, "${stream.displayName} volume cannot be modified while Do Not Disturb restricts policy changes.")
            }
            volumeMap[stream] = percent
            return LaunchResult(true, "${stream.displayName} volume set to $percent%.")
        }
    }

    private class FakeSmsLauncher : SmsLauncher {
        var lastNumber: String? = null
        var lastBody: String? = null
        var launchCount = 0
        var available = true

        override fun openSmsComposer(phoneNumber: String, messageBody: String): LaunchResult {
            if (!available) return LaunchResult(false, "No SMS messaging app was found on this device.")
            launchCount++
            lastNumber = phoneNumber
            lastBody = messageBody
            return LaunchResult(true, "Opened your messaging app with a draft for $phoneNumber.")
        }
    }

    private lateinit var infoProvider: FakePhase4InfoProvider
    private lateinit var actionPerformer: FakePhase4ActionPerformer
    private lateinit var contacts: FakeContactRepository
    private lateinit var smsLauncher: FakeSmsLauncher
    private var notificationSystemAccess = true
    private lateinit var executor: ToolExecutor

    @Before
    fun setUp() {
        NotificationAssistantStore.resetPreferences()
        infoProvider = FakePhase4InfoProvider()
        actionPerformer = FakePhase4ActionPerformer()
        contacts = FakeContactRepository()
        smsLauncher = FakeSmsLauncher()
        notificationSystemAccess = true

        executor = ToolExecutor(
            classifier = IntentClassifier(),
            deviceInfoTool = DeviceInfoTool(infoProvider),
            deviceActionTool = DeviceActionTool(actionPerformer),
            smsTool = SmsTool(smsLauncher, contacts),
            notificationTool = NotificationTool { notificationSystemAccess },
            permissionGranted = { true }
        )
    }

    @After
    fun tearDown() {
        NotificationAssistantStore.resetPreferences()
    }

    @Test
    fun flashlight_controlsHardwareAndHandlesUnavailableTorch() {
        val onRes = executor.tryHandle("EVE, turn on flashlight.")!!
        assertTrue(actionPerformer.torchState)
        assertTrue(onRes.spokenResponse.contains("turned on"))

        val offRes = executor.tryHandle("turn off flashlight")!!
        assertFalse(actionPerformer.torchState)
        assertTrue(offRes.spokenResponse.contains("turned off"))

        actionPerformer.torchAvailable = false
        val unavail = executor.tryHandle("turn on flashlight")!!
        assertFalse(actionPerformer.torchState)
        assertTrue(unavail.spokenResponse.contains("No camera flashlight"))
    }

    @Test
    fun volume_setsReadsAndRespectsDndAndPercentBounds() {
        val setMedia = executor.tryHandle("EVE, set media volume to 40 percent.")!!
        assertEquals(40, actionPerformer.volumeMap[VolumeStream.MEDIA])
        assertTrue(setMedia.spokenResponse.contains("40%"))

        val readMedia = executor.tryHandle("what is media volume")!!
        assertTrue(readMedia.spokenResponse.contains("40%"))

        // Out-of-bounds percentage rejected cleanly by IntentClassifier/DeviceActionTool
        val invalidDirect = DeviceActionTool(actionPerformer).setVolumePercent(VolumeStream.MEDIA, 150)
        assertTrue(invalidDirect.spokenResponse.contains("between 0 and 100"))

        // DND blocks ring volume modification honestly
        actionPerformer.dndBlockedStreams.add(VolumeStream.RING)
        val dndBlocked = executor.tryHandle("set ring volume to 80%")!!
        assertTrue(dndBlocked.spokenResponse.contains("Do Not Disturb"))
        assertEquals(70, actionPerformer.volumeMap[VolumeStream.RING])
    }

    @Test
    fun deviceStorageAndSettingsFallback_reportAccurately() {
        val storageRes = executor.tryHandle("EVE, how much storage is free?")!!
        assertTrue(storageRes.spokenResponse.contains("42.0 GB"))
        assertTrue(storageRes.spokenResponse.contains("128.0 GB"))

        // Battery includes Battery Saver active status
        val batteryRes = executor.tryHandle("what is my battery level")!!
        assertTrue(batteryRes.spokenResponse.contains("78%"))
        assertTrue(batteryRes.spokenResponse.contains("Battery Saver"))

        // Bluetooth toggle opens Bluetooth Settings honestly after confirmation
        val btPrompt = executor.tryHandle("turn on bluetooth")!!
        assertTrue(btPrompt.requiresConfirmation)
        val btExec = executor.tryHandle("yes")!!
        assertEquals(SettingsTarget.BLUETOOTH, actionPerformer.lastOpenedSettings)
        assertTrue(btExec.spokenResponse.contains("Bluetooth"))

        // Brightness / display fallback explanation
        actionPerformer.simulateSettingsFallbackMessage = "Display settings opened instead."
        executor.tryHandle("open brightness settings")
        val brightRes = executor.tryHandle("yes")!!
        assertEquals(SettingsTarget.BRIGHTNESS, actionPerformer.lastOpenedSettings)
        assertTrue(brightRes.spokenResponse.contains("Display settings"))
    }

    @Test
    fun smsAssistance_resolvesAmbiguousContactsRequiresConfirmationAndHandlesPermissionDenial() {
        contacts.addContact(ContactEntry("1", displayName = "Rahul Sharma", numbers = listOf(ContactNumber("9876543210", "Mobile"))))
        contacts.addContact(ContactEntry("2", displayName = "Rahul Verma", numbers = listOf(ContactNumber("9988776655", "Work"))))

        val step1 = executor.tryHandle("Send Rahul a message saying I'll reach in ten minutes.")!!
        assertTrue(step1.spokenResponse.contains("Rahul Sharma"))
        assertTrue(step1.spokenResponse.contains("Rahul Verma"))
        assertEquals(0, smsLauncher.launchCount)

        // Disambiguate contact -> shows preview & requires confirmation
        val step2 = executor.tryHandle("Rahul Sharma")!!
        assertTrue(step2.requiresConfirmation)
        assertTrue(step2.spokenResponse.contains("I'll reach in ten minutes"))
        assertEquals(0, smsLauncher.launchCount)

        // User confirms -> launches ACTION_SENDTO composer
        val step3 = executor.tryHandle("Yes")!!
        assertEquals(1, smsLauncher.launchCount)
        assertEquals("9876543210", smsLauncher.lastNumber)
        assertEquals("I'll reach in ten minutes", smsLauncher.lastBody)
        assertTrue(step3.spokenResponse.contains("Opened your messaging app"))

        // Denied READ_CONTACTS blocks contact lookup cleanly
        val deniedExecutor = ToolExecutor(
            smsTool = SmsTool(smsLauncher, FakeContactRepository(permissionGranted = false)),
            permissionGranted = { perm -> perm != Manifest.permission.READ_CONTACTS }
        )
        val denied = deniedExecutor.tryHandle("Prepare a message for Rahul.")!!
        assertEquals("permission_required", denied.toolId)
        assertEquals(1, smsLauncher.launchCount)
    }

    @Test
    fun notifications_enforceDefaultDisabledPrivacyFilteringLocalSummaryAndLifecycle() {
        // 1. Disabled by default
        assertFalse(NotificationAssistantStore.preferences.value.isEnabledByUser)
        assertFalse(NotificationAssistantStore.isCloudUploadPermitted())
        assertTrue(NotificationAssistantStore.isCloudUploadPermitted(explicitUserConsentForSelection = true))

        val sampleItems = listOf(
            NotificationItem("k1", "com.whatsapp", "WhatsApp", "Alice", "See you at 7", "msg", 2000L),
            NotificationItem("k2", "com.whatsapp", "WhatsApp", "Bob", "On my way", "msg", 1500L),
            NotificationItem("k3", "com.android.systemui", "System UI", "Battery", "Charging", "sys", 3000L),
            NotificationItem("k4", "com.spam.app", "SpamApp", "Sale", "50% off", "promo", 2500L)
        )

        // While disabled, store drops all incoming items
        NotificationAssistantStore.updateActiveNotifications(sampleItems)
        assertTrue(NotificationAssistantStore.notifications.value.isEmpty())

        // Without system access, NotificationTool denies cleanly
        notificationSystemAccess = false
        val noAccess = executor.tryHandle("EVE, read my latest notifications.")!!
        assertTrue(noAccess.spokenResponse.contains("Notification access is not enabled"))

        // Grant system access, but EVE toggle still off
        notificationSystemAccess = true
        val optOut = executor.tryHandle("read notifications")!!
        assertTrue(optOut.spokenResponse.contains("disabled in EVE"))

        // Enable Notification Assistant + ignore SpamApp package (category "sys" already ignored by default)
        NotificationAssistantStore.setEnabledByUser(true)
        NotificationAssistantStore.toggleIgnoredPackage("com.spam.app")
        NotificationAssistantStore.updateActiveNotifications(sampleItems)

        val stored = NotificationAssistantStore.notifications.value
        assertEquals(2, stored.size) // Only WhatsApp k1, k2 kept; sys & ignored package excluded
        assertTrue(stored.all { it.packageName == "com.whatsapp" })

        val summary = executor.tryHandle("EVE, summarize notifications from WhatsApp.")!!
        assertTrue(summary.spokenResponse.contains("WhatsApp (2)"))
        assertTrue(summary.spokenResponse.contains("Alice"))

        // Service disconnect clears active notification cache cleanly
        NotificationAssistantStore.setServiceConnected(false)
        assertTrue(NotificationAssistantStore.notifications.value.isEmpty())
    }

    @Test
    fun capabilityRegistry_exposesPhase4CapabilitiesAndConfirmationPolicies() {
        val ids = ToolRegistry.capabilities.map { it.id }.toSet()
        assertTrue("device_storage" in ids)
        assertTrue("flashlight_control" in ids)
        assertTrue("volume_control" in ids)
        assertTrue("prepare_sms" in ids)
        assertTrue("notification_assistant" in ids)

        val smsMeta = ToolRegistry.capabilities.first { it.id == "prepare_sms" }
        assertTrue(smsMeta.requiresConfirmation)
        assertTrue(Manifest.permission.READ_CONTACTS in smsMeta.requiredPermissions)
    }
}

package com.eve.assistant.tools

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import java.util.Locale
import kotlin.math.roundToInt

data class LaunchResult(val success: Boolean, val message: String)

enum class VolumeStream(val displayName: String, val streamType: Int) {
    MEDIA("Media", AudioManager.STREAM_MUSIC),
    RING("Ring", AudioManager.STREAM_RING),
    ALARM("Alarm", AudioManager.STREAM_ALARM),
    NOTIFICATION("Notification", AudioManager.STREAM_NOTIFICATION)
}

data class VolumeSnapshot(
    val stream: VolumeStream,
    val currentLevel: Int,
    val maxLevel: Int,
    val percent: Int,
    val isDndRestricted: Boolean = false
)

/**
 * Side-effecting Android action executor behind an interface for unit-test isolation.
 */
interface DeviceActionPerformer {
    fun launchApp(appNameQuery: String): LaunchResult
    fun createAlarm(hour24: Int, minute: Int, label: String): LaunchResult
    fun openUrl(url: String): LaunchResult
    fun openSystemSettings(target: SettingsTarget): LaunchResult
    fun shareText(content: String): LaunchResult

    fun hasFlashlight(): Boolean = false
    fun setFlashlight(enabled: Boolean): LaunchResult =
        LaunchResult(false, "Flashlight hardware is unavailable on this device.")

    fun getVolume(stream: VolumeStream): VolumeSnapshot? = null
    fun setVolumePercent(stream: VolumeStream, percent: Int): LaunchResult =
        LaunchResult(false, "Volume control is unavailable.")
}

class AndroidDeviceActionPerformer(private val context: Context) : DeviceActionPerformer {

    private val appContext = context.applicationContext

    override fun hasFlashlight(): Boolean {
        val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
        return runCatching {
            findTorchCameraId(cm) != null
        }.getOrDefault(false)
    }

    override fun setFlashlight(enabled: Boolean): LaunchResult {
        val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return LaunchResult(false, "Camera service is unavailable on this device.")
        val torchId = runCatching { findTorchCameraId(cm) }.getOrNull()
            ?: return LaunchResult(false, "No camera flashlight was found on this device.")

        return try {
            cm.setTorchMode(torchId, enabled)
            LaunchResult(true, if (enabled) "Flashlight turned on." else "Flashlight turned off.")
        } catch (e: CameraAccessException) {
            LaunchResult(false, "Cannot control flashlight right now because the camera is busy or restricted.")
        } catch (e: SecurityException) {
            LaunchResult(false, "Camera torch permission was denied by the system.")
        } catch (e: Exception) {
            LaunchResult(false, "Unable to toggle flashlight: ${e.localizedMessage ?: "hardware error"}")
        }
    }

    private fun findTorchCameraId(cm: CameraManager): String? {
        var fallbackId: String? = null
        for (id in cm.cameraIdList) {
            val chars = cm.getCameraCharacteristics(id)
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            if (!hasFlash) continue
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            if (facing == CameraCharacteristics.LENS_FACING_BACK) return id
            if (fallbackId == null) fallbackId = id
        }
        return fallbackId
    }

    override fun getVolume(stream: VolumeStream): VolumeSnapshot? {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        return runCatching {
            val max = am.getStreamMaxVolume(stream.streamType).coerceAtLeast(1)
            val cur = am.getStreamVolume(stream.streamType).coerceIn(0, max)
            val pct = ((cur.toFloat() / max.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
            val dndRestricted = isDndBlockingStream(stream)
            VolumeSnapshot(stream, cur, max, pct, dndRestricted)
        }.getOrNull()
    }

    override fun setVolumePercent(stream: VolumeStream, percent: Int): LaunchResult {
        if (percent !in 0..100) {
            return LaunchResult(false, "Please choose a volume percentage between 0 and 100.")
        }
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return LaunchResult(false, "Audio service is unavailable.")

        if (isDndBlockingStream(stream)) {
            return LaunchResult(
                false,
                "${stream.displayName} volume cannot be modified while Do Not Disturb restricts policy changes."
            )
        }

        return try {
            val min = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                am.getStreamMinVolume(stream.streamType)
            } else {
                0
            }
            val max = am.getStreamMaxVolume(stream.streamType).coerceAtLeast(1)
            val target = ((percent / 100f) * max).roundToInt().coerceIn(min, max)
            am.setStreamVolume(stream.streamType, target, 0)
            val actualPct = ((am.getStreamVolume(stream.streamType).toFloat() / max.toFloat()) * 100f)
                .roundToInt().coerceIn(0, 100)
            LaunchResult(true, "${stream.displayName} volume set to $actualPct%.")
        } catch (e: SecurityException) {
            LaunchResult(false, "Android Do Not Disturb policy prevented changing ${stream.displayName} volume.")
        } catch (e: Exception) {
            LaunchResult(false, "Could not adjust ${stream.displayName} volume.")
        }
    }

    private fun isDndBlockingStream(stream: VolumeStream): Boolean {
        if (stream != VolumeStream.RING && stream != VolumeStream.NOTIFICATION) return false
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        val filter = nm.currentInterruptionFilter
        val dndActive = filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        return dndActive && !nm.isNotificationPolicyAccessGranted
    }

    override fun launchApp(appNameQuery: String): LaunchResult {
        val pm = appContext.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val candidates = pm.queryIntentActivities(mainIntent, 0)
            .filter { it.activityInfo?.packageName != appContext.packageName }

        val needle = appNameQuery.trim().lowercase(Locale.getDefault())
        if (needle.isEmpty()) {
            return LaunchResult(false, "Please tell me which app to open.")
        }

        val labeled = candidates.mapNotNull { info ->
            val label = info.loadLabel(pm).toString().trim()
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            label to pkg
        }

        val match = labeled.firstOrNull { (label, _) -> label.equals(needle, ignoreCase = true) }
            ?: labeled.firstOrNull { (label, _) -> label.lowercase(Locale.getDefault()).startsWith(needle) }
            ?: labeled.firstOrNull { (label, _) -> label.lowercase(Locale.getDefault()).contains(needle) }

        if (match == null) {
            return LaunchResult(false, "I couldn't find an installed app matching \"$appNameQuery\".")
        }

        val launchIntent = pm.getLaunchIntentForPackage(match.second)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return LaunchResult(false, "Unable to launch ${match.first}.")

        return runCatching {
            appContext.startActivity(launchIntent)
            LaunchResult(true, "Opening ${match.first}.")
        }.getOrElse {
            LaunchResult(false, "Unable to open ${match.first}: ${it.localizedMessage ?: "system restriction"}")
        }
    }

    override fun createAlarm(hour24: Int, minute: Int, label: String): LaunchResult {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour24)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(appContext.packageManager) == null) {
            return LaunchResult(false, "No Clock app on this device can handle alarm creation.")
        }
        val formattedTime = format12Hour(hour24, minute)
        return runCatching {
            appContext.startActivity(intent)
            LaunchResult(true, "Opening your clock app to set an alarm for $formattedTime.")
        }.getOrElse {
            LaunchResult(false, "Failed to open alarm setup: ${it.localizedMessage ?: "system error"}")
        }
    }

    override fun openUrl(url: String): LaunchResult {
        val uri = runCatching { Uri.parse(url) }.getOrNull()
        val scheme = uri?.scheme?.lowercase(Locale.US)
        if (uri == null || (scheme != "http" && scheme != "https") || uri.host.isNullOrBlank()) {
            return LaunchResult(false, "That doesn't look like a valid website address.")
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            appContext.startActivity(intent)
            LaunchResult(true, "Opening ${uri.host}.")
        }.getOrElse {
            LaunchResult(false, "No browser could open ${uri.host}.")
        }
    }

    override fun openSystemSettings(target: SettingsTarget): LaunchResult {
        val intent = when (target) {
            SettingsTarget.MAIN -> Intent(Settings.ACTION_SETTINGS)
            SettingsTarget.WIFI -> Intent(Settings.ACTION_WIFI_SETTINGS)
            SettingsTarget.WIFI_PANEL -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                } else {
                    Intent(Settings.ACTION_WIFI_SETTINGS)
                }
            }
            SettingsTarget.BLUETOOTH -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            SettingsTarget.BATTERY -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            SettingsTarget.DISPLAY,
            SettingsTarget.BRIGHTNESS -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
            SettingsTarget.SOUND,
            SettingsTarget.VIBRATION -> Intent(Settings.ACTION_SOUND_SETTINGS)
            SettingsTarget.DND -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            SettingsTarget.LOCATION -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            SettingsTarget.NOTIFICATION_LISTENER -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            SettingsTarget.APP_DETAILS -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", appContext.packageName, null)
            }
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val label = targetLabel(target)
        val extraNote = when (target) {
            SettingsTarget.BRIGHTNESS -> " Android restricts direct brightness modification without system permissions, so I opened Display settings."
            SettingsTarget.VIBRATION -> " Vibration controls are available inside Sound settings."
            else -> ""
        }

        return runCatching {
            appContext.startActivity(intent)
            LaunchResult(true, "Opening $label.$extraNote")
        }.getOrElse {
            // Safe fallback to main settings if OEM ROM removes specialized sub-panel
            runCatching {
                val fallback = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                appContext.startActivity(fallback)
                LaunchResult(true, "$label isn't directly exposed by this device, so I opened main Settings instead.")
            }.getOrElse {
                LaunchResult(false, "Could not open $label on this device.")
            }
        }
    }

    override fun shareText(content: String): LaunchResult {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, content)
        }
        val chooser = Intent.createChooser(sendIntent, "Share via EVE").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            appContext.startActivity(chooser)
            LaunchResult(true, "Opening the share sheet.")
        }.getOrElse {
            LaunchResult(false, "Unable to open the share menu right now.")
        }
    }

    companion object {
        fun targetLabel(target: SettingsTarget): String = when (target) {
            SettingsTarget.MAIN -> "device settings"
            SettingsTarget.WIFI -> "Wi-Fi settings"
            SettingsTarget.WIFI_PANEL -> "Internet & Wi-Fi panel"
            SettingsTarget.BLUETOOTH -> "Bluetooth settings"
            SettingsTarget.BATTERY -> "battery optimization settings"
            SettingsTarget.DISPLAY -> "display settings"
            SettingsTarget.BRIGHTNESS -> "display brightness settings"
            SettingsTarget.SOUND -> "sound settings"
            SettingsTarget.VIBRATION -> "sound & vibration settings"
            SettingsTarget.DND -> "Do Not Disturb access settings"
            SettingsTarget.LOCATION -> "location settings"
            SettingsTarget.NOTIFICATION_LISTENER -> "notification access settings"
            SettingsTarget.APP_DETAILS -> "EVE app settings"
        }

        internal fun format12Hour(hour24: Int, minute: Int): String {
            val suffix = if (hour24 >= 12) "PM" else "AM"
            val hour12 = when (val h = hour24 % 12) {
                0 -> 12
                else -> h
            }
            return "%d:%02d %s".format(Locale.US, hour12, minute, suffix)
        }
    }
}

/**
 * Builds confirmation-gated [PendingToolAction] descriptors and safe direct device actions.
 */
class DeviceActionTool(private val performer: DeviceActionPerformer) {

    fun setFlashlight(enabled: Boolean): ToolResult {
        val res = performer.setFlashlight(enabled)
        return ToolResult(handled = true, toolId = "flashlight_control", spokenResponse = res.message)
    }

    fun setVolumePercent(stream: VolumeStream, percent: Int): ToolResult {
        val res = performer.setVolumePercent(stream, percent)
        return ToolResult(handled = true, toolId = "volume_control", spokenResponse = res.message)
    }

    fun readVolume(stream: VolumeStream): ToolResult {
        val snap = performer.getVolume(stream)
            ?: return ToolResult(true, "volume_control", "I couldn't read ${stream.displayName} volume right now.")
        return ToolResult(true, "volume_control", "${stream.displayName} volume is currently at ${snap.percent}%.")
    }

    fun prepareOpenApp(appName: String): PendingToolAction = PendingToolAction(
        toolId = "open_app",
        confirmationPrompt = "Do you want me to open $appName? Say yes to confirm or no to cancel.",
        execute = {
            val res = performer.launchApp(appName)
            ToolResult(handled = true, toolId = "open_app", spokenResponse = res.message)
        }
    )

    fun prepareSetAlarm(hour24: Int, minute: Int, label: String): PendingToolAction {
        val formatted = AndroidDeviceActionPerformer.format12Hour(hour24, minute)
        return PendingToolAction(
            toolId = "set_alarm",
            confirmationPrompt = "Do you want me to set an alarm for $formatted? Say yes to confirm or no to cancel.",
            execute = {
                val res = performer.createAlarm(hour24, minute, label)
                ToolResult(handled = true, toolId = "set_alarm", spokenResponse = res.message)
            }
        )
    }

    fun prepareOpenWebsite(url: String, displayName: String): PendingToolAction = PendingToolAction(
        toolId = "open_website",
        confirmationPrompt = "Do you want me to open $displayName in your browser? Say yes to confirm or no to cancel.",
        execute = {
            val res = performer.openUrl(url)
            ToolResult(handled = true, toolId = "open_website", spokenResponse = res.message)
        }
    )

    fun prepareOpenSettings(target: SettingsTarget): PendingToolAction {
        val name = AndroidDeviceActionPerformer.targetLabel(target)
        return PendingToolAction(
            toolId = "open_settings",
            confirmationPrompt = "Do you want me to open $name? Say yes to confirm or no to cancel.",
            execute = {
                val res = performer.openSystemSettings(target)
                ToolResult(handled = true, toolId = "open_settings", spokenResponse = res.message)
            }
        )
    }

    fun prepareShareText(content: String): PendingToolAction = PendingToolAction(
        toolId = "share_text",
        confirmationPrompt = "Do you want me to open the share menu for that text? Say yes to confirm or no to cancel.",
        execute = {
            val res = performer.shareText(content)
            ToolResult(handled = true, toolId = "share_text", spokenResponse = res.message)
        }
    )
}

package com.eve.assistant.tools

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.provider.Settings
import java.util.Locale

data class LaunchResult(val success: Boolean, val message: String)

/**
 * Side-effecting Android action executor behind an interface for unit-test isolation.
 */
interface DeviceActionPerformer {
    fun launchApp(appNameQuery: String): LaunchResult
    fun createAlarm(hour24: Int, minute: Int, label: String): LaunchResult
    fun openUrl(url: String): LaunchResult
    fun openSystemSettings(target: SettingsTarget): LaunchResult
    fun shareText(content: String): LaunchResult
}

class AndroidDeviceActionPerformer(private val context: Context) : DeviceActionPerformer {

    private val appContext = context.applicationContext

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
            SettingsTarget.BLUETOOTH -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            SettingsTarget.BATTERY -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            SettingsTarget.APP_DETAILS -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", appContext.packageName, null)
            }
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val label = when (target) {
            SettingsTarget.MAIN -> "device settings"
            SettingsTarget.WIFI -> "Wi-Fi settings"
            SettingsTarget.BLUETOOTH -> "Bluetooth settings"
            SettingsTarget.BATTERY -> "battery optimization settings"
            SettingsTarget.APP_DETAILS -> "EVE app settings"
        }

        return runCatching {
            appContext.startActivity(intent)
            LaunchResult(true, "Opening $label.")
        }.getOrElse {
            LaunchResult(false, "Could not open $label on this device.")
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
 * Builds confirmation-gated [PendingToolAction] descriptors for system actions.
 */
class DeviceActionTool(private val performer: DeviceActionPerformer) {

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
        val name = when (target) {
            SettingsTarget.MAIN -> "device settings"
            SettingsTarget.WIFI -> "Wi-Fi settings"
            SettingsTarget.BLUETOOTH -> "Bluetooth settings"
            SettingsTarget.BATTERY -> "battery optimization settings"
            SettingsTarget.APP_DETAILS -> "EVE app settings"
        }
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

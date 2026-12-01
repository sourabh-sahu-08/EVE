package com.eve.assistant.tools

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BatterySnapshot(
    val levelPercent: Int,
    val isCharging: Boolean,
    val isPowerSaveMode: Boolean? = null
)

data class StorageSnapshot(
    val availableBytes: Long,
    val totalBytes: Long
)

data class WifiSnapshot(
    val isEnabled: Boolean,
    val isConnected: Boolean
)

enum class NetworkTransport { WIFI, CELLULAR, ETHERNET, OFFLINE, UNKNOWN }

/**
 * Abstraction for reading local device telemetry so [DeviceInfoTool] stays unit-testable.
 */
interface DeviceInfoProvider {
    fun getBatterySnapshot(): BatterySnapshot?
    fun getNetworkTransport(): NetworkTransport
    fun getDeviceModelLabel(): String
    fun getAndroidVersionLabel(): String
    fun getCurrentEpochMs(): Long
    fun getStorageSnapshot(): StorageSnapshot? = null
    fun getWifiSnapshot(): WifiSnapshot? = null
}

class AndroidDeviceInfoProvider(private val context: Context) : DeviceInfoProvider {

    private val appContext = context.applicationContext

    override fun getBatterySnapshot(): BatterySnapshot? {
        val batteryStatus = appContext.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        ) ?: return null
        val level = batteryStatus.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = batteryStatus.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return null

        val percent = ((level * 100f) / scale).toInt().coerceIn(0, 100)
        val status = batteryStatus.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val pm = runCatching { appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager }.getOrNull()
        val powerSave = runCatching { pm?.isPowerSaveMode }.getOrNull()
        return BatterySnapshot(percent, charging, powerSave)
    }

    override fun getNetworkTransport(): NetworkTransport {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return NetworkTransport.UNKNOWN
        val network = cm.activeNetwork ?: return NetworkTransport.OFFLINE
        val caps = cm.getNetworkCapabilities(network) ?: return NetworkTransport.OFFLINE
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransport.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.CELLULAR
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkTransport.ETHERNET
            else -> NetworkTransport.UNKNOWN
        }
    }

    override fun getStorageSnapshot(): StorageSnapshot? {
        return runCatching {
            val stat = StatFs(Environment.getDataDirectory().path)
            StorageSnapshot(
                availableBytes = stat.availableBytes,
                totalBytes = stat.totalBytes
            )
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    override fun getWifiSnapshot(): WifiSnapshot? {
        return runCatching {
            val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
            val enabled = wm.isWifiEnabled
            val connected = getNetworkTransport() == NetworkTransport.WIFI
            WifiSnapshot(isEnabled = enabled, isConnected = connected)
        }.getOrNull()
    }

    override fun getDeviceModelLabel(): String {
        val manufacturer = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
        val model = Build.MODEL
        return if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model"
    }

    override fun getAndroidVersionLabel(): String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"

    override fun getCurrentEpochMs(): Long = System.currentTimeMillis()
}

/**
 * Read-only local telemetry tool: time/date, battery, connectivity, storage, and device identity.
 */
class DeviceInfoTool(private val provider: DeviceInfoProvider) {

    fun getTimeAndDate(): ToolResult {
        val now = Date(provider.getCurrentEpochMs())
        val timeText = SimpleDateFormat("h:mm a", Locale.getDefault()).format(now)
        val dateText = SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.getDefault()).format(now)
        return ToolResult(
            handled = true,
            toolId = "device_time_date",
            spokenResponse = "It's $timeText on $dateText."
        )
    }

    fun getBatteryStatus(): ToolResult {
        val snapshot = provider.getBatterySnapshot()
        val msg = if (snapshot == null) {
            "I couldn't read the battery level right now."
        } else {
            val chargePart = if (snapshot.isCharging) "and currently charging" else "and not charging"
            val saverPart = if (snapshot.isPowerSaveMode == true) ". Battery Saver is active" else ""
            "Your battery is at ${snapshot.levelPercent}% $chargePart$saverPart."
        }
        return ToolResult(
            handled = true,
            toolId = "device_battery",
            spokenResponse = msg
        )
    }

    fun getConnectivityStatus(): ToolResult {
        val wifi = provider.getWifiSnapshot()
        val msg = when (provider.getNetworkTransport()) {
            NetworkTransport.WIFI -> "You are connected to the internet via Wi-Fi."
            NetworkTransport.CELLULAR -> {
                if (wifi != null && !wifi.isEnabled) {
                    "You are connected to mobile cellular data with Wi-Fi turned off."
                } else {
                    "You are connected to mobile cellular data."
                }
            }
            NetworkTransport.ETHERNET -> "You are connected via Ethernet."
            NetworkTransport.OFFLINE -> {
                if (wifi != null && wifi.isEnabled) {
                    "Wi-Fi is enabled, but you appear offline with no active internet connection."
                } else {
                    "You appear to be offline with no active network connection."
                }
            }
            NetworkTransport.UNKNOWN -> "Network status is currently unavailable."
        }
        return ToolResult(
            handled = true,
            toolId = "device_connectivity",
            spokenResponse = msg
        )
    }

    fun getStorageInfo(): ToolResult {
        val storage = provider.getStorageSnapshot()
            ?: return ToolResult(true, "device_storage", "I couldn't read internal storage statistics on this device.")
        val availGb = formatGb(storage.availableBytes)
        val totalGb = formatGb(storage.totalBytes)
        return ToolResult(
            handled = true,
            toolId = "device_storage",
            spokenResponse = "You have $availGb GB free out of $totalGb GB total internal storage."
        )
    }

    fun getDeviceInfo(): ToolResult {
        val msg = "You're running EVE on a ${provider.getDeviceModelLabel()} with ${provider.getAndroidVersionLabel()}."
        return ToolResult(
            handled = true,
            toolId = "device_info",
            spokenResponse = msg
        )
    }

    companion object {
        fun formatGb(bytes: Long): String {
            val gb = bytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
            return "%.1f".format(Locale.US, gb)
        }
    }
}

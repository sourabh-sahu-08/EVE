package com.eve.assistant.tools

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BatterySnapshot(val levelPercent: Int, val isCharging: Boolean)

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
        return BatterySnapshot(percent, charging)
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

    override fun getDeviceModelLabel(): String {
        val manufacturer = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
        val model = Build.MODEL
        return if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model"
    }

    override fun getAndroidVersionLabel(): String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"

    override fun getCurrentEpochMs(): Long = System.currentTimeMillis()
}

/**
 * Read-only local telemetry tool: time/date, battery, connectivity, and device identity.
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
        } else if (snapshot.isCharging) {
            "Your battery is at ${snapshot.levelPercent}% and currently charging."
        } else {
            "Your battery is at ${snapshot.levelPercent}%."
        }
        return ToolResult(
            handled = true,
            toolId = "device_battery",
            spokenResponse = msg
        )
    }

    fun getConnectivityStatus(): ToolResult {
        val msg = when (provider.getNetworkTransport()) {
            NetworkTransport.WIFI -> "You are connected to the internet via Wi-Fi."
            NetworkTransport.CELLULAR -> "You are connected to mobile cellular data."
            NetworkTransport.ETHERNET -> "You are connected via Ethernet."
            NetworkTransport.OFFLINE -> "You appear to be offline with no active network connection."
            NetworkTransport.UNKNOWN -> "Network status is currently unavailable."
        }
        return ToolResult(
            handled = true,
            toolId = "device_connectivity",
            spokenResponse = msg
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
}

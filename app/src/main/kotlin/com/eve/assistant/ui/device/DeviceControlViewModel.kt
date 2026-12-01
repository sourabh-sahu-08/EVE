package com.eve.assistant.ui.device

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.eve.assistant.tools.AndroidDeviceActionPerformer
import com.eve.assistant.tools.AndroidDeviceInfoProvider
import com.eve.assistant.tools.DeviceActionPerformer
import com.eve.assistant.tools.DeviceInfoProvider
import com.eve.assistant.tools.DeviceInfoTool
import com.eve.assistant.tools.NetworkTransport
import com.eve.assistant.tools.SettingsTarget
import com.eve.assistant.tools.VolumeSnapshot
import com.eve.assistant.tools.VolumeStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DeviceControlUiState(
    val isLoading: Boolean = true,
    val hasFlashlight: Boolean = false,
    val isFlashlightOn: Boolean = false,
    val volumes: List<VolumeSnapshot> = emptyList(),
    val batteryPercent: Int? = null,
    val isCharging: Boolean = false,
    val isPowerSaveMode: Boolean? = null,
    val connectivityLabel: String = "Checking...",
    val wifiEnabled: Boolean? = null,
    val storageFreeLabel: String = "--",
    val storageTotalLabel: String = "--",
    val deviceModel: String = "--",
    val androidVersion: String = "--",
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

class DeviceControlViewModel @JvmOverloads constructor(
    application: Application,
    private var infoProvider: DeviceInfoProvider = AndroidDeviceInfoProvider(application),
    private var actionPerformer: DeviceActionPerformer = AndroidDeviceActionPerformer(application)
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(DeviceControlUiState())
    val uiState: StateFlow<DeviceControlUiState> = _uiState.asStateFlow()

    private var refreshJob: Job? = null

    init {
        refresh()
    }

    fun refresh() {
        refreshJob?.cancel()
        _uiState.update { it.copy(isLoading = true) }
        refreshJob = viewModelScope.launch(Dispatchers.IO) {
            val hasFlash = runCatching { actionPerformer.hasFlashlight() }.getOrDefault(false)
            val battery = runCatching { infoProvider.getBatterySnapshot() }.getOrNull()
            val transport = runCatching { infoProvider.getNetworkTransport() }.getOrDefault(NetworkTransport.UNKNOWN)
            val wifi = runCatching { infoProvider.getWifiSnapshot() }.getOrNull()
            val storage = runCatching { infoProvider.getStorageSnapshot() }.getOrNull()
            val model = runCatching { infoProvider.getDeviceModelLabel() }.getOrDefault("--")
            val os = runCatching { infoProvider.getAndroidVersionLabel() }.getOrDefault("--")
            val vols = VolumeStream.entries.mapNotNull { stream ->
                runCatching { actionPerformer.getVolume(stream) }.getOrNull()
            }

            val connLabel = when (transport) {
                NetworkTransport.WIFI -> "Connected via Wi-Fi"
                NetworkTransport.CELLULAR -> "Mobile Cellular Data"
                NetworkTransport.ETHERNET -> "Ethernet"
                NetworkTransport.OFFLINE -> "Offline"
                NetworkTransport.UNKNOWN -> "Unavailable"
            }

            _uiState.update {
                it.copy(
                    isLoading = false,
                    hasFlashlight = hasFlash,
                    volumes = vols,
                    batteryPercent = battery?.levelPercent,
                    isCharging = battery?.isCharging ?: false,
                    isPowerSaveMode = battery?.isPowerSaveMode,
                    connectivityLabel = connLabel,
                    wifiEnabled = wifi?.isEnabled,
                    storageFreeLabel = storage?.let { s -> "${DeviceInfoTool.formatGb(s.availableBytes)} GB" } ?: "Unavailable",
                    storageTotalLabel = storage?.let { s -> "${DeviceInfoTool.formatGb(s.totalBytes)} GB" } ?: "Unavailable",
                    deviceModel = model,
                    androidVersion = os
                )
            }
        }
    }

    fun toggleFlashlight(enable: Boolean) {
        val result = actionPerformer.setFlashlight(enable)
        _uiState.update {
            it.copy(
                isFlashlightOn = if (result.success) enable else it.isFlashlightOn,
                statusMessage = if (result.success) result.message else null,
                errorMessage = if (!result.success) result.message else null
            )
        }
    }

    fun setVolume(stream: VolumeStream, percent: Int) {
        val result = actionPerformer.setVolumePercent(stream, percent)
        val refreshedVols = VolumeStream.entries.mapNotNull { s ->
            runCatching { actionPerformer.getVolume(s) }.getOrNull()
        }
        _uiState.update {
            it.copy(
                volumes = refreshedVols,
                statusMessage = if (result.success) result.message else null,
                errorMessage = if (!result.success) result.message else null
            )
        }
    }

    fun openSettings(target: SettingsTarget) {
        val res = actionPerformer.openSystemSettings(target)
        _uiState.update {
            it.copy(
                statusMessage = if (res.success) res.message else null,
                errorMessage = if (!res.success) res.message else null
            )
        }
    }

    override fun onCleared() {
        refreshJob?.cancel()
        super.onCleared()
    }
}

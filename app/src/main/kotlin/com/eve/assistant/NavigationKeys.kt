package com.eve.assistant

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable
data object HomeKey : NavKey

@Serializable
data object HistoryKey : NavKey

@Serializable
data object SettingsKey : NavKey

@Serializable
data object VoiceSettingsKey : NavKey

@Serializable
data object PrivacyPermissionsKey : NavKey

@Serializable
data object UsageKey : NavKey

@Serializable
data object CallManagementKey : NavKey

@Serializable
data object DeviceControlKey : NavKey

@Serializable
data object ContactsKey : NavKey

@Serializable
data class SmsAssistanceKey(
    val contactName: String = "",
    val phoneNumber: String = ""
) : NavKey

@Serializable
data object NotificationsKey : NavKey

@Serializable
data object MemoryManagementKey : NavKey

@Serializable
data object TasksKey : NavKey

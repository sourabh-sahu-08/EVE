package com.eve.assistant

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import com.eve.assistant.ui.calling.CallManagementScreen
import com.eve.assistant.ui.contacts.ContactsScreen
import com.eve.assistant.ui.device.DeviceControlScreen
import com.eve.assistant.ui.history.HistoryScreen
import com.eve.assistant.ui.home.HomeScreen
import com.eve.assistant.ui.home.HomeViewModel
import com.eve.assistant.ui.memory.MemoryManagementScreen
import com.eve.assistant.ui.memory.MemoryViewModel
import com.eve.assistant.ui.notifications.NotificationsScreen
import com.eve.assistant.ui.settings.PrivacyPermissionsScreen
import com.eve.assistant.ui.settings.SettingsScreen
import com.eve.assistant.ui.settings.SettingsViewModel
import com.eve.assistant.ui.settings.VoiceSettingsScreen
import com.eve.assistant.ui.sms.SmsAssistanceScreen
import com.eve.assistant.ui.tasks.TasksScreen
import com.eve.assistant.ui.tasks.TasksViewModel
import com.eve.assistant.ui.usage.UsageScreen

/**
 * Root navigation graph managing transitions across all EVE application screens.
 */
@Composable
fun MainNavigation() {
    val backStack = rememberNavBackStack(HomeKey)
    val homeViewModel: HomeViewModel = viewModel()
    val settingsViewModel: SettingsViewModel = viewModel()

    NavDisplay(
        backStack = backStack,
        onBack = { backStack.removeLastOrNull() },
        entryProvider = entryProvider {
            entry<HomeKey> {
                HomeScreen(
                    onNavigateToHistory = { backStack.add(HistoryKey) },
                    onNavigateToSettings = { backStack.add(SettingsKey) },
                    onNavigateToTasks = { backStack.add(TasksKey) },
                    viewModel = homeViewModel
                )
            }
            entry<HistoryKey> {
                HistoryScreen(
                    onNavigateBack = { backStack.removeLastOrNull() }
                )
            }
            entry<SettingsKey> {
                SettingsScreen(
                    onNavigateBack = { backStack.removeLastOrNull() },
                    onNavigateToVoiceSettings = { backStack.add(VoiceSettingsKey) },
                    onNavigateToPrivacy = { backStack.add(PrivacyPermissionsKey) },
                    onNavigateToUsage = { backStack.add(UsageKey) },
                    onNavigateToCallManagement = { backStack.add(CallManagementKey) },
                    onNavigateToDeviceControl = { backStack.add(DeviceControlKey) },
                    onNavigateToContacts = { backStack.add(ContactsKey) },
                    onNavigateToSmsAssistance = { backStack.add(SmsAssistanceKey()) },
                    onNavigateToNotifications = { backStack.add(NotificationsKey) },
                    onNavigateToMemoryManagement = { backStack.add(MemoryManagementKey) },
                    onNavigateToTasks = { backStack.add(TasksKey) },
                    viewModel = settingsViewModel
                )
            }
            entry<VoiceSettingsKey> {
                VoiceSettingsScreen(
                    onNavigateBack = { backStack.removeLastOrNull() },
                    viewModel = settingsViewModel
                )
            }
            entry<PrivacyPermissionsKey> {
                PrivacyPermissionsScreen(
                    onNavigateBack = { backStack.removeLastOrNull() },
                    viewModel = settingsViewModel
                )
            }
            entry<UsageKey> {
                UsageScreen(
                    onNavigateBack = { backStack.removeLastOrNull() }
                )
            }
            entry<CallManagementKey> {
                CallManagementScreen(
                    onNavigateBack = { backStack.removeLastOrNull() }
                )
            }
            entry<DeviceControlKey> {
                DeviceControlScreen(
                    onNavigateBack = { backStack.removeLastOrNull() }
                )
            }
            entry<ContactsKey> {
                ContactsScreen(
                    onNavigateBack = { backStack.removeLastOrNull() },
                    onComposeSms = { name, number ->
                        backStack.add(SmsAssistanceKey(contactName = name, phoneNumber = number))
                    }
                )
            }
            entry<SmsAssistanceKey> { key ->
                SmsAssistanceScreen(
                    onNavigateBack = { backStack.removeLastOrNull() },
                    prefillContactName = key.contactName,
                    prefillPhoneNumber = key.phoneNumber
                )
            }
            entry<NotificationsKey> {
                NotificationsScreen(
                    onNavigateBack = { backStack.removeLastOrNull() }
                )
            }
            entry<MemoryManagementKey> {
                val memoryViewModel: MemoryViewModel = viewModel()
                MemoryManagementScreen(
                    onNavigateBack = { backStack.removeLastOrNull() },
                    viewModel = memoryViewModel
                )
            }
            entry<TasksKey> {
                val tasksViewModel: TasksViewModel = viewModel()
                TasksScreen(
                    onNavigateBack = { backStack.removeLastOrNull() },
                    viewModel = tasksViewModel
                )
            }
        }
    )
}

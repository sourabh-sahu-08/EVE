package com.eve.assistant

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import com.eve.assistant.ui.history.HistoryScreen
import com.eve.assistant.ui.home.HomeScreen
import com.eve.assistant.ui.home.HomeViewModel
import com.eve.assistant.ui.calling.CallManagementScreen
import com.eve.assistant.ui.settings.PrivacyPermissionsScreen
import com.eve.assistant.ui.settings.SettingsScreen
import com.eve.assistant.ui.settings.SettingsViewModel
import com.eve.assistant.ui.settings.VoiceSettingsScreen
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
        }
    )
}

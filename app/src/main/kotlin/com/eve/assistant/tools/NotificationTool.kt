package com.eve.assistant.tools

import com.eve.assistant.notifications.NotificationAssistantStore

/**
 * Local voice handler for reading and summarizing permitted notifications.
 * Strictly local by default — never uploads notification contents to cloud AI.
 */
class NotificationTool(
    private val hasSystemAccess: () -> Boolean
) {

    fun readOrSummarize(appFilter: String? = null, summarize: Boolean = false): ToolResult {
        if (!hasSystemAccess()) {
            return ToolResult(
                handled = true,
                toolId = "notification_assistant",
                spokenResponse = "Notification access is not enabled. Grant EVE Notification Access in Settings or Notification Assistance to read notifications."
            )
        }
        val prefs = NotificationAssistantStore.preferences.value
        if (!prefs.isEnabledByUser) {
            return ToolResult(
                handled = true,
                toolId = "notification_assistant",
                spokenResponse = "Notification reading is currently disabled in EVE. Enable it in the Notification Assistance screen."
            )
        }

        val items = NotificationAssistantStore.notifications.value
        val filtered = if (appFilter.isNullOrBlank()) {
            items
        } else {
            items.filter {
                it.appLabel.contains(appFilter, ignoreCase = true) ||
                    it.packageName.contains(appFilter, ignoreCase = true)
            }
        }

        if (filtered.isEmpty()) {
            val targetDesc = if (appFilter.isNullOrBlank()) "permitted notifications" else "notifications from $appFilter"
            return ToolResult(true, "notification_assistant", "There are no active $targetDesc right now.")
        }

        val spoken = if (summarize) {
            NotificationAssistantStore.summarizeLocally(filtered, appFilter)
        } else {
            val latest = filtered.take(3).joinToString(". ") { item ->
                val detail = if (item.title.isNotBlank() && item.text.isNotBlank()) {
                    "${item.title}: ${item.text}"
                } else {
                    item.title.ifBlank { item.text }
                }
                "From ${item.appLabel}, $detail"
            }
            val extra = if (filtered.size > 3) " Plus ${filtered.size - 3} more." else ""
            "$latest.$extra"
        }

        return ToolResult(
            handled = true,
            toolId = "notification_assistant",
            spokenResponse = spoken
        )
    }
}

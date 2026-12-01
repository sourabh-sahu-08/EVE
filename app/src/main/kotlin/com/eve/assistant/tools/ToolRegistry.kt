package com.eve.assistant.tools

import android.Manifest

/**
 * Central catalog describing all on-device assistant capabilities and their requirements.
 */
object ToolRegistry {

    val capabilities: List<ToolMetadata> = listOf(
        ToolMetadata(
            id = "device_time_date",
            displayName = "Date & Time",
            description = "Reads current local time and calendar date",
            requiresConfirmation = false
        ),
        ToolMetadata(
            id = "device_battery",
            displayName = "Battery Telemetry",
            description = "Reads current battery percentage and charging status",
            requiresConfirmation = false
        ),
        ToolMetadata(
            id = "device_connectivity",
            displayName = "Network Status",
            description = "Checks Wi-Fi, cellular, or offline connectivity",
            requiresConfirmation = false,
            requiredPermissions = listOf(Manifest.permission.ACCESS_NETWORK_STATE)
        ),
        ToolMetadata(
            id = "device_info",
            displayName = "Device Info",
            description = "Reports phone manufacturer, model, and Android OS version",
            requiresConfirmation = false
        ),
        ToolMetadata(
            id = "device_storage",
            displayName = "Device Storage",
            description = "Reads available and total internal device storage using StatFs",
            requiresConfirmation = false
        ),
        ToolMetadata(
            id = "flashlight_control",
            displayName = "Flashlight Control",
            description = "Turns camera torch flashlight on or off safely",
            requiresConfirmation = false
        ),
        ToolMetadata(
            id = "volume_control",
            displayName = "Volume Control",
            description = "Reads and adjusts media, ring, alarm, and notification volume",
            requiresConfirmation = false
        ),
        ToolMetadata(
            id = "prepare_sms",
            displayName = "SMS Assistance",
            description = "Resolves contact and prepares SMS draft in system Messages app after confirmation",
            requiresConfirmation = true,
            requiredPermissions = listOf(Manifest.permission.READ_CONTACTS)
        ),
        ToolMetadata(
            id = "notification_assistant",
            displayName = "Notification Assistant",
            description = "Reads and locally summarizes permitted notifications when enabled",
            requiresConfirmation = false
        ),
        ToolMetadata(
            id = "open_app",
            displayName = "App Launcher",
            description = "Opens an installed application on the device",
            requiresConfirmation = true
        ),
        ToolMetadata(
            id = "set_alarm",
            displayName = "Set Alarm",
            description = "Opens system Clock alarm setup with time & label",
            requiresConfirmation = true,
            requiredPermissions = listOf(Manifest.permission.SET_ALARM)
        ),
        ToolMetadata(
            id = "open_website",
            displayName = "Open Website",
            description = "Opens an HTTPS URL in the default browser",
            requiresConfirmation = true
        ),
        ToolMetadata(
            id = "open_settings",
            displayName = "System Settings",
            description = "Navigates directly to Wi-Fi, Bluetooth, Battery, or main settings",
            requiresConfirmation = true
        ),
        ToolMetadata(
            id = "share_text",
            displayName = "Share Text",
            description = "Opens Android's share sheet after user confirmation",
            requiresConfirmation = true
        ),
        ToolMetadata(
            id = "schedule_reminder",
            displayName = "Scheduled Reminder",
            description = "Schedules a local Android notification at a requested time",
            requiresConfirmation = false,
            requiredPermissions = listOf(Manifest.permission.POST_NOTIFICATIONS)
        ),
        ToolMetadata("cancel_reminder", "Cancel Reminder", "Cancels the next pending local reminder", false),
        ToolMetadata("reschedule_reminder", "Reschedule Reminder", "Moves the next pending reminder to a new time", false, listOf(Manifest.permission.POST_NOTIFICATIONS)),
        ToolMetadata(
            id = "notes_reminders",
            displayName = "Private Notes",
            description = "Saves and reads local notes strictly on-device; scheduled reminders are separate",
            requiresConfirmation = false
        ),
        ToolMetadata(
            id = "clear_notes",
            displayName = "Clear Local Notes",
            description = "Permanently deletes all locally saved notes after confirmation",
            requiresConfirmation = true
        ),
        ToolMetadata(
            id = "save_memory",
            displayName = "Save Personal Memory",
            description = "Saves a user-approved preference or personal fact locally after confirmation",
            requiresConfirmation = true
        ),
        ToolMetadata(
            id = "search_memory",
            displayName = "Search Personal Memory",
            description = "Retrieves relevant user-approved local memories without cloud AI",
            requiresConfirmation = false
        ),
        ToolMetadata(
            id = "update_memory",
            displayName = "Update Personal Memory",
            description = "Updates an existing user-approved memory locally after confirmation",
            requiresConfirmation = true
        ),
        ToolMetadata(
            id = "delete_memory",
            displayName = "Delete Personal Memory",
            description = "Deletes an existing user-approved memory locally after confirmation",
            requiresConfirmation = true
        ),
        ToolMetadata(
            id = "list_memories",
            displayName = "List Personal Memories",
            description = "Lists saved local memories on-device",
            requiresConfirmation = false
        ),
        ToolMetadata(
            id = "call_contact",
            displayName = "Call Contact",
            description = "Resolves contact and places phone call after explicit confirmation",
            requiresConfirmation = true,
            requiredPermissions = listOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_CONTACTS)
        ),
        ToolMetadata(
            id = "call_number",
            displayName = "Call Phone Number",
            description = "Places an outgoing phone call to a specified number after confirmation",
            requiresConfirmation = true,
            requiredPermissions = listOf(Manifest.permission.CALL_PHONE)
        ),
        ToolMetadata(
            id = "redial_call",
            displayName = "Redial Last Call",
            description = "Redials the most recent outgoing phone number after confirmation",
            requiresConfirmation = true,
            requiredPermissions = listOf(Manifest.permission.CALL_PHONE)
        ),
        ToolMetadata(
            id = "search_contact",
            displayName = "Search Contacts",
            description = "Searches device address book for contact phone numbers",
            requiresConfirmation = false,
            requiredPermissions = listOf(Manifest.permission.READ_CONTACTS)
        ),
        ToolMetadata(
            id = "in_call_control",
            displayName = "In-Call Controls",
            description = "Answers, rejects, hangs up, mutes, or toggles speaker for phone calls",
            requiresConfirmation = false
        ),
        ToolMetadata(
            id = "call_history",
            displayName = "Call History Queries",
            description = "Answers questions about missed calls, yesterday's calls, and recent callers locally",
            requiresConfirmation = false,
            requiredPermissions = listOf(Manifest.permission.READ_CALL_LOG)
        )
    )
}

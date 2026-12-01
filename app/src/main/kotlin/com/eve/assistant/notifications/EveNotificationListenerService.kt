package com.eve.assistant.notifications

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Android NotificationListenerService providing privacy-gated local reading of permitted notifications.
 * Disabled by default unless both Android Notification Access and EVE's explicit user toggle are enabled.
 */
class EveNotificationListenerService : NotificationListenerService() {

    override fun onCreate() {
        super.onCreate()
        NotificationAssistantStore.init(this)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationAssistantStore.setServiceConnected(true)
        refreshSnapshot()
    }

    override fun onListenerDisconnected() {
        NotificationAssistantStore.setServiceConnected(false)
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        NotificationAssistantStore.setServiceConnected(false)
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val posted = sbn ?: return
        if (!NotificationAssistantStore.preferences.value.isEnabledByUser) {
            NotificationAssistantStore.clearAllNotifications()
            return
        }
        val item = toNotificationItem(posted) ?: return
        NotificationAssistantStore.upsertNotification(item)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key ?: return
        NotificationAssistantStore.removeNotification(key)
    }

    private fun refreshSnapshot() {
        if (!NotificationAssistantStore.preferences.value.isEnabledByUser) {
            NotificationAssistantStore.clearAllNotifications()
            return
        }
        val list = runCatching { activeNotifications?.mapNotNull { toNotificationItem(it) }.orEmpty() }
            .getOrDefault(emptyList())
        NotificationAssistantStore.updateActiveNotifications(list)
    }

    private fun toNotificationItem(sbn: StatusBarNotification): NotificationItem? {
        if (sbn.packageName == packageName) return null
        val notif = sbn.notification ?: return null
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return null
        if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) return null

        val extras = notif.extras ?: return null
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()

        if (title.isBlank() && text.isBlank()) return null

        val appLabel = runCatching {
            val pm = applicationContext.packageManager
            val appInfo = pm.getApplicationInfo(sbn.packageName, 0)
            pm.getApplicationLabel(appInfo).toString().trim()
        }.getOrDefault(sbn.packageName)

        return NotificationItem(
            key = sbn.key,
            packageName = sbn.packageName,
            appLabel = appLabel,
            title = title,
            text = text,
            category = notif.category ?: "general",
            postedAtMillis = sbn.postTime
        )
    }

    companion object {
        fun isNotificationAccessGranted(context: Context): Boolean {
            val cn = ComponentName(context, EveNotificationListenerService::class.java)
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
            return flat.split(':').any { it.equals(cn.flattenToString(), ignoreCase = true) || it.contains(cn.shortClassName) }
        }
    }
}

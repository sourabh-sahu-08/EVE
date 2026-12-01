package com.eve.assistant.notifications

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

data class NotificationItem(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val category: String,
    val postedAtMillis: Long
)

data class NotificationFilterPreferences(
    val isEnabledByUser: Boolean = false, // Disabled by default for strict privacy
    val ignoredPackages: Set<String> = emptySet(),
    val ignoredCategories: Set<String> = setOf("service", "sys", "progress", "transport")
)

/**
 * Ephemeral in-memory store and local filter/summarizer for permitted notifications.
 * Never persists notification contents to disk and never uploads notification contents to cloud AI by default.
 */
object NotificationAssistantStore {

    private val _notifications = MutableStateFlow<List<NotificationItem>>(emptyList())
    val notifications: StateFlow<List<NotificationItem>> = _notifications.asStateFlow()

    private val _preferences = MutableStateFlow(NotificationFilterPreferences())
    val preferences: StateFlow<NotificationFilterPreferences> = _preferences.asStateFlow()

    private val _isServiceConnected = MutableStateFlow(false)
    val isServiceConnected: StateFlow<Boolean> = _isServiceConnected.asStateFlow()

    private var appContext: Context? = null

    fun init(context: Context) {
        val ctx = context.applicationContext
        if (appContext != null) return
        appContext = ctx
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _preferences.value = NotificationFilterPreferences(
            isEnabledByUser = prefs.getBoolean(KEY_ENABLED, false),
            ignoredPackages = prefs.getStringSet(KEY_IGNORED_PACKAGES, emptySet())?.toSet().orEmpty(),
            ignoredCategories = prefs.getStringSet(
                KEY_IGNORED_CATEGORIES,
                setOf("service", "sys", "progress", "transport")
            )?.toSet().orEmpty()
        )
    }

    fun setServiceConnected(connected: Boolean) {
        _isServiceConnected.value = connected
        if (!connected) {
            _notifications.value = emptyList()
        }
    }

    fun setEnabledByUser(enabled: Boolean, context: Context? = null) {
        context?.let { init(it) }
        _preferences.update { it.copy(isEnabledByUser = enabled) }
        savePrefs()
        if (!enabled) {
            _notifications.value = emptyList()
        }
    }

    fun toggleIgnoredPackage(packageName: String, context: Context? = null) {
        context?.let { init(it) }
        _preferences.update { cur ->
            val next = if (packageName in cur.ignoredPackages) {
                cur.ignoredPackages - packageName
            } else {
                cur.ignoredPackages + packageName
            }
            cur.copy(ignoredPackages = next)
        }
        savePrefs()
    }

    fun toggleIgnoredCategory(category: String, context: Context? = null) {
        context?.let { init(it) }
        val normalized = category.lowercase(Locale.US)
        _preferences.update { cur ->
            val next = if (normalized in cur.ignoredCategories) {
                cur.ignoredCategories - normalized
            } else {
                cur.ignoredCategories + normalized
            }
            cur.copy(ignoredCategories = next)
        }
        savePrefs()
    }

    fun updateActiveNotifications(rawItems: List<NotificationItem>) {
        val prefs = _preferences.value
        if (!prefs.isEnabledByUser) {
            _notifications.value = emptyList()
            return
        }
        _notifications.value = filterPermitted(rawItems, prefs)
    }

    fun upsertNotification(item: NotificationItem) {
        val prefs = _preferences.value
        if (!prefs.isEnabledByUser) return
        val filtered = filterPermitted(listOf(item), prefs)
        if (filtered.isEmpty()) {
            removeNotification(item.key)
            return
        }
        _notifications.update { cur ->
            (filtered + cur.filterNot { it.key == item.key })
                .sortedByDescending { it.postedAtMillis }
                .take(40)
        }
    }

    fun removeNotification(key: String) {
        _notifications.update { cur -> cur.filterNot { it.key == key } }
    }

    fun clearAllNotifications() {
        _notifications.value = emptyList()
    }

    fun resetPreferences(context: Context? = null) {
        context?.let { init(it) }
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.edit { clear() }
        _preferences.value = NotificationFilterPreferences()
        _notifications.value = emptyList()
    }

    fun filterPermitted(
        items: List<NotificationItem>,
        prefs: NotificationFilterPreferences = _preferences.value
    ): List<NotificationItem> {
        if (!prefs.isEnabledByUser) return emptyList()
        return items.filter { item ->
            item.packageName !in prefs.ignoredPackages &&
                item.category.lowercase(Locale.US) !in prefs.ignoredCategories &&
                (item.title.isNotBlank() || item.text.isNotBlank())
        }.sortedByDescending { it.postedAtMillis }
    }

    fun summarizeLocally(
        items: List<NotificationItem> = _notifications.value,
        appFilter: String? = null
    ): String {
        val filtered = if (appFilter.isNullOrBlank()) {
            items
        } else {
            items.filter {
                it.appLabel.contains(appFilter, ignoreCase = true) ||
                    it.packageName.contains(appFilter, ignoreCase = true)
            }
        }

        if (filtered.isEmpty()) {
            return if (appFilter.isNullOrBlank()) {
                "You have no permitted notifications right now."
            } else {
                "You have no permitted notifications from $appFilter."
            }
        }

        val grouped = filtered.groupBy { it.appLabel }
        val parts = grouped.entries.take(4).map { (app, list) ->
            val topPreview = list.first().let { n ->
                if (n.title.isNotBlank() && n.text.isNotBlank()) "${n.title}: ${n.text}"
                else n.title.ifBlank { n.text }
            }.take(70)
            "$app (${list.size}): $topPreview"
        }
        return if (appFilter.isNullOrBlank()) {
            "You have ${filtered.size} active notifications. " + parts.joinToString(". ")
        } else {
            "Summary for $appFilter (${filtered.size}): " + parts.joinToString(". ")
        }
    }

    /**
     * Enforces strict privacy policy: private notification content is NEVER uploaded to cloud AI
     * unless explicit per-action user consent is granted.
     */
    fun isCloudUploadPermitted(explicitUserConsentForSelection: Boolean = false): Boolean {
        return explicitUserConsentForSelection
    }

    private fun savePrefs() {
        val ctx = appContext ?: return
        val prefs = _preferences.value
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            putBoolean(KEY_ENABLED, prefs.isEnabledByUser)
            putStringSet(KEY_IGNORED_PACKAGES, prefs.ignoredPackages)
            putStringSet(KEY_IGNORED_CATEGORIES, prefs.ignoredCategories)
        }
    }

    private const val PREFS_NAME = "eve_notification_prefs"
    private const val KEY_ENABLED = "notification_assistant_enabled"
    private const val KEY_IGNORED_PACKAGES = "ignored_packages"
    private const val KEY_IGNORED_CATEGORIES = "ignored_categories"
}

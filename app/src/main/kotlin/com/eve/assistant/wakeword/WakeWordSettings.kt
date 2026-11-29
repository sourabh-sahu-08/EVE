package com.eve.assistant.wakeword

import android.content.Context
import androidx.core.content.edit

private const val PREFS_NAME = "eve_wakeword_prefs"
private const val KEY_ALWAYS_ON = "is_always_on_enabled"
private const val KEY_SENSITIVITY = "sensitivity_score"
private const val DEFAULT_SENSITIVITY = 1.5f

/**
 * Thin wrapper around SharedPreferences for wake-word settings.
 * Thread-safe reads; writes are lightweight and infrequent.
 */
class WakeWordSettings(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isAlwaysOnEnabled: Boolean
        get() = prefs.getBoolean(KEY_ALWAYS_ON, false)
        set(value) = prefs.edit { putBoolean(KEY_ALWAYS_ON, value) }

    /**
     * Detection sensitivity passed to [OfflineWakeWordEngine] as keywordsScore.
     * Higher = more sensitive (more false positives). Default 1.5.
     */
    var sensitivityScore: Float
        get() = prefs.getFloat(KEY_SENSITIVITY, DEFAULT_SENSITIVITY)
        set(value) = prefs.edit { putFloat(KEY_SENSITIVITY, value) }
}

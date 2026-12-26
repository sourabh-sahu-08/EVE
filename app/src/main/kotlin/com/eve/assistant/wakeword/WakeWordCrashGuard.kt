package com.eve.assistant.wakeword

import android.content.Context
import java.io.File

/**
 * File-backed cross-process crash latch for [WakeWordService].
 *
 * Uses plain files in `filesDir` (rather than SharedPreferences, which caches values per-process)
 * so the main UI process (`com.eve.assistant`) and the isolated native process (`:wakeword`)
 * share consistent crash-containment state.
 *
 * If native Sherpa-ONNX / ORT throws an uncaught C++ exception (`SIGABRT`), the `:wakeword`
 * process aborts immediately without running Kotlin `finally` blocks. Leaving the attempt marker
 * behind allows EVE to detect the native crash on the next inspection and disable wake-word
 * auto-retries instead of crashing repeatedly.
 */
object WakeWordCrashGuard {

    private const val ATTEMPT_FILE = "wakeword_native_attempt.flag"
    private const val UNAVAILABLE_FILE = "wakeword_unavailable_reason.txt"

    private const val DEFAULT_CRASH_REASON =
        "On-device wake-word engine aborted during native inference (incompatible KWS model). Manual voice control remains active."

    /**
     * Marks the beginning of a native engine lifecycle (init / inference).
     *
     * @return `true` if safe to proceed, `false` if a previous native crash or persisted
     * unavailability state blocks execution.
     */
    @Synchronized
    fun beginNativeExecution(context: Context): Boolean {
        val dir = context.filesDir ?: return true
        val unavailableFile = File(dir, UNAVAILABLE_FILE)
        if (unavailableFile.exists()) {
            return false
        }
        val attemptFile = File(dir, ATTEMPT_FILE)
        if (attemptFile.exists()) {
            // Previous `:wakeword` process terminated mid-JNI without calling markNativeHealthy/release.
            attemptFile.delete()
            markUnavailable(context, DEFAULT_CRASH_REASON)
            return false
        }
        runCatching {
            attemptFile.parentFile?.mkdirs()
            attemptFile.writeText(System.currentTimeMillis().toString(), Charsets.UTF_8)
        }
        return true
    }

    /**
     * Clears the active native attempt marker once native execution or clean shutdown completes safely.
     */
    @Synchronized
    fun clearAttemptMarker(context: Context) {
        val dir = context.filesDir ?: return
        runCatching {
            val attemptFile = File(dir, ATTEMPT_FILE)
            if (attemptFile.exists()) attemptFile.delete()
        }
    }

    /**
     * Inspects whether a previous native execution left an unresolved crash marker
     * (indicating a hard native abort like `SIGABRT`). If found, converts it into a
     * persisted unavailable state and disables always-on wake word.
     */
    @Synchronized
    fun checkAndLatchUnresolvedCrash(context: Context): String? {
        val dir = context.filesDir ?: return null
        val unavailableFile = File(dir, UNAVAILABLE_FILE)
        if (unavailableFile.exists()) {
            return runCatching { unavailableFile.readText(Charsets.UTF_8).trim() }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: DEFAULT_CRASH_REASON
        }
        val attemptFile = File(dir, ATTEMPT_FILE)
        if (attemptFile.exists()) {
            attemptFile.delete()
            markUnavailable(context, DEFAULT_CRASH_REASON)
            WakeWordSettings(context).isAlwaysOnEnabled = false
            return DEFAULT_CRASH_REASON
        }
        return null
    }

    /**
     * Persists that wake-word detection is unavailable so EVE will not enter a restart loop.
     */
    @Synchronized
    fun markUnavailable(context: Context, reason: String) {
        val dir = context.filesDir ?: return
        val cleanReason = reason.trim().ifBlank { DEFAULT_CRASH_REASON }
        runCatching {
            dir.mkdirs()
            val attemptFile = File(dir, ATTEMPT_FILE)
            if (attemptFile.exists()) attemptFile.delete()
            File(dir, UNAVAILABLE_FILE).writeText(cleanReason, Charsets.UTF_8)
        }
    }

    /**
     * Returns the persisted unavailability diagnostic reason, or `null` if available.
     */
    @Synchronized
    fun getUnavailableReason(context: Context): String? {
        val dir = context.filesDir ?: return null
        val file = File(dir, UNAVAILABLE_FILE)
        if (!file.exists()) return null
        return runCatching { file.readText(Charsets.UTF_8).trim() }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_CRASH_REASON
    }

    @Synchronized
    fun isUnavailable(context: Context): Boolean = getUnavailableReason(context) != null

    /**
     * Clears persisted crash/unavailability markers ONLY upon an explicit user-triggered re-check.
     */
    @Synchronized
    fun clearUnavailableForUserRecheck(context: Context) {
        val dir = context.filesDir ?: return
        runCatching {
            File(dir, ATTEMPT_FILE).delete()
            File(dir, UNAVAILABLE_FILE).delete()
        }
    }
}

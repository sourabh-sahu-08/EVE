package com.eve.assistant.wakeword

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.eve.assistant.MainActivity
import com.eve.assistant.R
import com.eve.assistant.tools.AndroidReminderScheduler
import android.util.Log

private const val TAG = "BootReceiver"
private const val CHANNEL_ID = "eve_boot_channel"
private const val NOTIF_ID = 1002

/**
 * Receives BOOT_COMPLETED and, if Always-On Listening was enabled before reboot,
 * posts a notification asking the user to re-open EVE to restart listening.
 *
 * Android 15 prohibits starting a microphone foreground service directly from
 * BOOT_COMPLETED, so we cannot auto-restart the service here.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        Log.d(TAG, "Boot completed received")
        AndroidReminderScheduler(context).restoreAfterReboot()

        val settings = WakeWordSettings(context)
        if (!settings.isAlwaysOnEnabled || WakeWordCrashGuard.isUnavailable(context)) return

        // Post a notification — user must tap to reopen EVE and restart listening
        postRestartNotification(context)
    }

    private fun postRestartNotification(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "Skipping boot notification — POST_NOTIFICATIONS not granted")
            return
        }

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(CHANNEL_ID, "EVE Boot Reminder", NotificationManager.IMPORTANCE_DEFAULT)
        nm.createNotificationChannel(channel)

        val openPi = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("auto_start_wake_word", true)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("EVE: Tap to restart listening")
            .setContentText("Always-on listening stopped after reboot. Tap to re-enable.")
            .setContentIntent(openPi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        runCatching { nm.notify(NOTIF_ID, notif) }
            .onSuccess { Log.i(TAG, "Boot restart notification posted") }
            .onFailure { Log.w(TAG, "Failed to post boot notification: ${it.message}") }
    }
}

package com.eve.assistant.wakeword

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.eve.assistant.MainActivity
import com.eve.assistant.R

private const val CHANNEL_ID = "eve_wake_word_channel"
private const val CHANNEL_NAME = "EVE Always-On Listening"
internal const val NOTIFICATION_ID = 1001

/**
 * Creates and manages the persistent foreground-service notification shown while
 * EVE is listening for the "Hey Eve" wake phrase.
 */
class WakeWordNotificationManager(private val context: Context) {

    init { createChannel() }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Shown while EVE listens for 'Hey Eve' on-device"
            setShowBadge(false)
        }
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)
    }

    fun buildListeningNotification(): Notification {
        // Tap opens EVE
        val openIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        // "Stop Listening" action
        val stopIntent = PendingIntent.getService(
            context, 1,
            Intent(context, WakeWordService::class.java).apply {
                action = WakeWordService.ACTION_STOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("EVE Voice Assistant")
            .setContentText("Listening for \"Hey Eve\"…")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "Stop Listening", stopIntent)
            .build()
    }
}

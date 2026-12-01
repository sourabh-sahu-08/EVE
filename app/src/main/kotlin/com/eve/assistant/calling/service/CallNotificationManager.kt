package com.eve.assistant.calling.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.eve.assistant.R
import com.eve.assistant.calling.DialerActivity
import com.eve.assistant.calling.model.ActiveCallState
import com.eve.assistant.calling.model.CallStateEnum

/**
 * Pure policy verifier for notification call action authorization.
 */
object CallNotificationActionPolicy {
    const val ACTION_ANSWER = "com.eve.assistant.calling.ACTION_ANSWER_CALL"
    const val ACTION_DECLINE = "com.eve.assistant.calling.ACTION_DECLINE_CALL"
    const val ACTION_HANGUP = "com.eve.assistant.calling.ACTION_HANGUP_CALL"

    fun isActionAuthorized(
        action: String?,
        state: ActiveCallState,
        serviceBound: Boolean
    ): Boolean {
        if (!serviceBound) return false
        return when (action) {
            ACTION_ANSWER, ACTION_DECLINE -> state.callState == CallStateEnum.RINGING
            ACTION_HANGUP -> state.isCallActive
            else -> false
        }
    }
}

/**
 * Manages official Android CallStyle incoming and ongoing call notifications
 * with Android 15 permission and full-screen intent compliance.
 */
class CallNotificationManager(private val context: Context) {

    private val appContext = context.applicationContext
    private val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun canUseFullScreenIntent(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            nm.canUseFullScreenIntent()
        } else {
            true
        }
    }

    fun updateForState(state: ActiveCallState) {
        if (!state.isCallActive) {
            cancel()
            return
        }
        if (!hasNotificationPermission()) {
            return
        }

        ensureChannels()

        val callerLabel = state.remoteDisplayName
            .ifBlank { state.remoteNumber }
            .ifBlank { "Incoming Call" }

        val fullScreenIntent = Intent(appContext, DialerActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_NO_USER_ACTION
            putExtra(DialerActivity.EXTRA_SHOW_ACTIVE_CALL, true)
        }
        val contentPi = PendingIntent.getActivity(
            appContext,
            REQ_CONTENT,
            fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            buildApi31CallStyleNotification(state, callerLabel, contentPi)
        } else {
            buildLegacyCompatNotification(state, callerLabel, contentPi)
        }

        nm.notify(CALL_NOTIFICATION_ID, notification)
    }

    fun cancel() {
        nm.cancel(CALL_NOTIFICATION_ID)
    }

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val incomingChannel = NotificationChannel(
                CHANNEL_INCOMING,
                "Incoming Calls",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "High-priority alerts for incoming phone calls"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val ongoingChannel = NotificationChannel(
                CHANNEL_ONGOING,
                "Ongoing Calls",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Status notification for active EVE calls"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(incomingChannel)
            nm.createNotificationChannel(ongoingChannel)
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
    private fun buildApi31CallStyleNotification(
        state: ActiveCallState,
        callerLabel: String,
        contentPi: PendingIntent
    ): Notification {
        val caller = Person.Builder()
            .setName(callerLabel)
            .setImportant(true)
            .build()

        val channelId = if (state.isIncomingRinging) CHANNEL_INCOMING else CHANNEL_ONGOING
        val builder = Notification.Builder(appContext, channelId)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(contentPi)
            .setCategory(Notification.CATEGORY_CALL)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)

        if (state.isIncomingRinging) {
            val declinePi = receiverPendingIntent(CallNotificationActionPolicy.ACTION_DECLINE, REQ_DECLINE)
            val answerPi = receiverPendingIntent(CallNotificationActionPolicy.ACTION_ANSWER, REQ_ANSWER)
            builder.setStyle(Notification.CallStyle.forIncomingCall(caller, declinePi, answerPi))
            if (canUseFullScreenIntent()) {
                builder.setFullScreenIntent(contentPi, true)
            }
        } else {
            val hangUpPi = receiverPendingIntent(CallNotificationActionPolicy.ACTION_HANGUP, REQ_HANGUP)
            builder.setStyle(Notification.CallStyle.forOngoingCall(caller, hangUpPi))
            builder.setUsesChronometer(state.callState == CallStateEnum.ACTIVE)
        }

        return builder.build()
    }

    private fun buildLegacyCompatNotification(
        state: ActiveCallState,
        callerLabel: String,
        contentPi: PendingIntent
    ): Notification {
        val channelId = if (state.isIncomingRinging) CHANNEL_INCOMING else CHANNEL_ONGOING
        val statusText = when (state.callState) {
            CallStateEnum.RINGING -> "Incoming call"
            CallStateEnum.DIALING -> "Dialing..."
            CallStateEnum.CONNECTING -> "Connecting..."
            CallStateEnum.ACTIVE -> "Ongoing call"
            CallStateEnum.HOLDING -> "Call on hold"
            else -> "Call"
        }
        val builder = NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(callerLabel)
            .setContentText(statusText)
            .setContentIntent(contentPi)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(
                if (state.isIncomingRinging) NotificationCompat.PRIORITY_HIGH
                else NotificationCompat.PRIORITY_LOW
            )

        if (state.isIncomingRinging) {
            builder.addAction(
                0,
                "Decline",
                receiverPendingIntent(CallNotificationActionPolicy.ACTION_DECLINE, REQ_DECLINE)
            )
            builder.addAction(
                0,
                "Answer",
                receiverPendingIntent(CallNotificationActionPolicy.ACTION_ANSWER, REQ_ANSWER)
            )
            if (canUseFullScreenIntent()) {
                builder.setFullScreenIntent(contentPi, true)
            }
        } else {
            builder.addAction(
                0,
                "Hang Up",
                receiverPendingIntent(CallNotificationActionPolicy.ACTION_HANGUP, REQ_HANGUP)
            )
        }

        return builder.build()
    }

    private fun receiverPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(appContext, CallActionReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        const val CALL_NOTIFICATION_ID = 2001
        const val CHANNEL_INCOMING = "eve_incoming_calls"
        const val CHANNEL_ONGOING = "eve_ongoing_calls"
        private const val REQ_CONTENT = 2100
        private const val REQ_ANSWER = 2101
        private const val REQ_DECLINE = 2102
        private const val REQ_HANGUP = 2103
    }
}

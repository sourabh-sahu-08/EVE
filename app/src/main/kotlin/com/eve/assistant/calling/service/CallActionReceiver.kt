package com.eve.assistant.calling.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Non-exported receiver handling Answer / Decline / Hang Up actions from CallStyle notifications.
 */
class CallActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        val currentState = CallStateHolder.callState.value
        val serviceBound = CallStateHolder.hasBoundService()
        if (!CallNotificationActionPolicy.isActionAuthorized(action, currentState, serviceBound)) {
            return
        }

        when (action) {
            CallNotificationActionPolicy.ACTION_ANSWER -> CallStateHolder.answer()
            CallNotificationActionPolicy.ACTION_DECLINE -> CallStateHolder.reject()
            CallNotificationActionPolicy.ACTION_HANGUP -> CallStateHolder.hangUp()
        }
    }
}

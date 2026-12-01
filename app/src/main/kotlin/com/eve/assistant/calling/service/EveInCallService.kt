package com.eve.assistant.calling.service

import android.content.Intent
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import com.eve.assistant.calling.DialerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/**
 * Android Telecom InCallService implementation for EVE.
 * Bound by Android when EVE is the default dialer and an incoming or outgoing call occurs.
 * Manages CallStyle incoming/ongoing notifications in compliance with Android 15 background rules.
 */
class EveInCallService : InCallService() {

    private var notificationManager: CallNotificationManager? = null
    private var serviceScope: CoroutineScope? = null
    private var stateObserverJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        notificationManager = CallNotificationManager(this)
        CallStateHolder.registerService(this)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        serviceScope = scope
        stateObserverJob = CallStateHolder.callState
            .onEach { state ->
                notificationManager?.updateForState(state)
            }
            .launchIn(scope)
    }

    override fun onDestroy() {
        stateObserverJob?.cancel()
        stateObserverJob = null
        serviceScope?.cancel()
        serviceScope = null
        notificationManager?.cancel()
        notificationManager = null
        CallStateHolder.unregisterService(this)
        super.onDestroy()
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        CallStateHolder.onCallAdded(call)
        notificationManager?.updateForState(CallStateHolder.callState.value)

        // Rely primarily on CallStyle fullScreenIntent notification for background/lockscreen calls.
        // Attempt direct launch only where system permits; never fail on Android 10–15 background restrictions.
        if (notificationManager?.canUseFullScreenIntent() == true || !CallStateHolder.callState.value.isIncomingRinging) {
            try {
                val intent = Intent(this, DialerActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(DialerActivity.EXTRA_SHOW_ACTIVE_CALL, true)
                }
                startActivity(intent)
            } catch (_: Exception) {
                // Background activity start denied by Android OS; CallStyle notification remains active
            }
        }
    }

    override fun onCallRemoved(call: Call) {
        CallStateHolder.onCallRemoved(call)
        notificationManager?.updateForState(CallStateHolder.callState.value)
        super.onCallRemoved(call)
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState) {
        super.onCallAudioStateChanged(audioState)
        CallStateHolder.onAudioStateChanged(audioState)
    }
}

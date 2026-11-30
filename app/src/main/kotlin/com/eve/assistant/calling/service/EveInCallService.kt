package com.eve.assistant.calling.service

import android.content.Intent
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import com.eve.assistant.calling.DialerActivity

/**
 * Android Telecom InCallService implementation for EVE.
 * Bound by Android when EVE is the default dialer and an incoming or outgoing call occurs.
 */
class EveInCallService : InCallService() {

    override fun onCreate() {
        super.onCreate()
        CallStateHolder.registerService(this)
    }

    override fun onDestroy() {
        CallStateHolder.unregisterService(this)
        super.onDestroy()
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        CallStateHolder.onCallAdded(call)

        // Launch DialerActivity to display incoming/active call UI if app is in background
        try {
            val intent = Intent(this, DialerActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(DialerActivity.EXTRA_SHOW_ACTIVE_CALL, true)
            }
            startActivity(intent)
        } catch (_: Exception) {
            // Activity launch from background might be restricted on Android 10+ without full-screen notification
        }
    }

    override fun onCallRemoved(call: Call) {
        CallStateHolder.onCallRemoved(call)
        super.onCallRemoved(call)
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState) {
        super.onCallAudioStateChanged(audioState)
        CallStateHolder.onAudioStateChanged(audioState)
    }
}

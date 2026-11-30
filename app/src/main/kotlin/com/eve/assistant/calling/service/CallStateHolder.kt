package com.eve.assistant.calling.service

import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.VideoProfile
import com.eve.assistant.calling.model.ActiveCallState
import com.eve.assistant.calling.model.CallStateEnum
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Singleton state holder bridging Android's [EveInCallService] with EVE's UI and voice engine.
 */
object CallStateHolder {

    private val _callState = MutableStateFlow(ActiveCallState())
    val callState: StateFlow<ActiveCallState> = _callState.asStateFlow()

    private var activeTelecomCall: Call? = null
    private var inCallServiceRef: EveInCallService? = null

    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private var durationTimerJob: Job? = null

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            updateFromTelecomCall(call)
        }

        override fun onDetailsChanged(call: Call, details: Call.Details) {
            updateFromTelecomCall(call)
        }
    }

    fun registerService(service: EveInCallService) {
        inCallServiceRef = service
    }

    fun unregisterService(service: EveInCallService) {
        if (inCallServiceRef == service) {
            inCallServiceRef = null
        }
    }

    fun onCallAdded(call: Call) {
        activeTelecomCall?.unregisterCallback(callCallback)
        activeTelecomCall = call
        call.registerCallback(callCallback)
        updateFromTelecomCall(call)
    }

    fun onCallRemoved(call: Call) {
        if (activeTelecomCall == call) {
            call.unregisterCallback(callCallback)
            activeTelecomCall = null
            stopDurationTimer()

            _callState.update { it.copy(callState = CallStateEnum.DISCONNECTED) }

            scope.launch {
                delay(2000)
                _callState.update { ActiveCallState() }
            }
        }
    }

    fun onAudioStateChanged(audioState: CallAudioState) {
        val isSpeaker = audioState.route == CallAudioState.ROUTE_SPEAKER
        val isMuted = audioState.isMuted
        _callState.update {
            it.copy(
                isMuted = isMuted,
                isSpeakerOn = isSpeaker
            )
        }
    }

    fun answer(): Boolean {
        val call = activeTelecomCall ?: return false
        return try {
            call.answer(VideoProfile.STATE_AUDIO_ONLY)
            true
        } catch (e: Exception) {
            false
        }
    }

    fun reject(): Boolean {
        val call = activeTelecomCall ?: return false
        return try {
            call.reject(false, null)
            true
        } catch (e: Exception) {
            false
        }
    }

    fun hangUp(): Boolean {
        val call = activeTelecomCall ?: return false
        return try {
            call.disconnect()
            true
        } catch (e: Exception) {
            false
        }
    }

    fun setMuted(muted: Boolean): Boolean {
        val service = inCallServiceRef ?: return false
        return try {
            service.setMuted(muted)
            _callState.update { it.copy(isMuted = muted) }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun setSpeakerOn(speakerOn: Boolean): Boolean {
        val service = inCallServiceRef ?: return false
        return try {
            val route = if (speakerOn) {
                CallAudioState.ROUTE_SPEAKER
            } else {
                CallAudioState.ROUTE_EARPIECE
            }
            service.setAudioRoute(route)
            _callState.update { it.copy(isSpeakerOn = speakerOn) }
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun updateFromTelecomCall(call: Call) {
        val telecomState = call.state
        val mappedState = mapTelecomState(telecomState)

        val handleUri = call.details?.handle
        val rawNumber = handleUri?.schemeSpecificPart ?: ""
        val callerName = call.details?.callerDisplayName ?: ""

        val isHolding = telecomState == Call.STATE_HOLDING

        if (mappedState == CallStateEnum.ACTIVE) {
            startDurationTimer()
        } else if (mappedState == CallStateEnum.DISCONNECTED || mappedState == CallStateEnum.IDLE) {
            stopDurationTimer()
        }

        _callState.update {
            it.copy(
                callState = mappedState,
                remoteNumber = rawNumber.ifEmpty { it.remoteNumber },
                remoteDisplayName = callerName.ifEmpty { it.remoteDisplayName },
                isHolding = isHolding
            )
        }
    }

    private fun mapTelecomState(state: Int): CallStateEnum {
        return when (state) {
            Call.STATE_NEW,
            Call.STATE_CONNECTING,
            Call.STATE_SELECT_PHONE_ACCOUNT -> CallStateEnum.CONNECTING
            Call.STATE_DIALING -> CallStateEnum.DIALING
            Call.STATE_RINGING -> CallStateEnum.RINGING
            Call.STATE_ACTIVE -> CallStateEnum.ACTIVE
            Call.STATE_HOLDING -> CallStateEnum.HOLDING
            Call.STATE_DISCONNECTING -> CallStateEnum.DISCONNECTING
            Call.STATE_DISCONNECTED -> CallStateEnum.DISCONNECTED
            else -> CallStateEnum.IDLE
        }
    }

    private fun startDurationTimer() {
        if (durationTimerJob?.isActive == true) return
        durationTimerJob = scope.launch {
            var seconds = 0L
            while (isActive) {
                delay(1000)
                seconds++
                _callState.update { it.copy(durationSeconds = seconds) }
            }
        }
    }

    private fun stopDurationTimer() {
        durationTimerJob?.cancel()
        durationTimerJob = null
    }

    /**
     * For unit tests: manually simulate call states.
     */
    fun simulateStateForTest(state: ActiveCallState) {
        _callState.value = state
    }

    fun reset() {
        activeTelecomCall = null
        inCallServiceRef = null
        stopDurationTimer()
        _callState.value = ActiveCallState()
    }
}

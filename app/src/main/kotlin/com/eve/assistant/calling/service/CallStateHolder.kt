package com.eve.assistant.calling.service

import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.DisconnectCause
import android.telecom.VideoProfile
import com.eve.assistant.calling.model.ActiveCallState
import com.eve.assistant.calling.model.CallStateEnum
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Singleton state holder bridging Android's [EveInCallService] with EVE's UI and voice engine.
 * Tracks real Telecom call states (including REJECTED and FAILED disconnect causes),
 * guards against rapid call-switch race conditions, and cleans up on service unbind.
 */
object CallStateHolder {

    private val _callState = MutableStateFlow(ActiveCallState())
    val callState: StateFlow<ActiveCallState> = _callState.asStateFlow()

    private var activeTelecomCall: Call? = null
    private var inCallServiceRef: EveInCallService? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var durationTimerJob: Job? = null
    private var resetStateJob: Job? = null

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
        _callState.update { it.copy(supportsInCallControls = true) }
    }

    fun unregisterService(service: EveInCallService) {
        if (inCallServiceRef == service) {
            inCallServiceRef = null
            activeTelecomCall?.unregisterCallback(callCallback)
            activeTelecomCall = null
            stopDurationTimer()
            resetStateJob?.cancel()
            _callState.value = ActiveCallState(supportsInCallControls = false)
        }
    }

    fun hasBoundService(): Boolean = inCallServiceRef != null && activeTelecomCall != null

    fun onCallAdded(call: Call) {
        resetStateJob?.cancel()
        resetStateJob = null
        activeTelecomCall?.unregisterCallback(callCallback)
        activeTelecomCall = call
        call.registerCallback(callCallback)
        updateFromTelecomCall(call)
    }

    fun onCallRemoved(call: Call) {
        if (activeTelecomCall == call) {
            call.unregisterCallback(callCallback)
            val terminal = classifyDisconnectState(
                disconnectCode = call.details?.disconnectCause?.code,
                disconnectReason = call.details?.disconnectCause?.reason
                    ?: call.details?.disconnectCause?.label?.toString()
            )
            activeTelecomCall = null
            stopDurationTimer()

            _callState.update { current ->
                val resolvedState = when {
                    current.callState == CallStateEnum.REJECTED -> CallStateEnum.REJECTED
                    current.callState == CallStateEnum.FAILED -> CallStateEnum.FAILED
                    else -> terminal.first
                }
                current.copy(
                    callState = resolvedState,
                    errorMessage = current.errorMessage ?: terminal.second
                )
            }

            scheduleStateReset()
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
        if (_callState.value.callState != CallStateEnum.RINGING) return false
        return try {
            call.answer(VideoProfile.STATE_AUDIO_ONLY)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun reject(): Boolean {
        val call = activeTelecomCall ?: return false
        if (_callState.value.callState != CallStateEnum.RINGING) return false
        return try {
            call.reject(false, null)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun hangUp(): Boolean {
        val call = activeTelecomCall ?: return false
        if (!_callState.value.isCallActive) return false
        return try {
            call.disconnect()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun setMuted(muted: Boolean): Boolean {
        val service = inCallServiceRef ?: return false
        if (!_callState.value.isCallActive) return false
        return try {
            service.setMuted(muted)
            _callState.update { it.copy(isMuted = muted) }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun setSpeakerOn(speakerOn: Boolean): Boolean {
        val service = inCallServiceRef ?: return false
        if (!_callState.value.isCallActive) return false
        return try {
            val route = if (speakerOn) {
                CallAudioState.ROUTE_SPEAKER
            } else {
                CallAudioState.ROUTE_EARPIECE
            }
            service.setAudioRoute(route)
            _callState.update { it.copy(isSpeakerOn = speakerOn) }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun updateFromTelecomCall(call: Call) {
        val telecomState = call.state
        val handleUri = call.details?.handle
        val rawNumber = handleUri?.schemeSpecificPart ?: ""
        val callerName = call.details?.callerDisplayName ?: ""

        var errorMsg: String? = null
        val mappedState = if (telecomState == Call.STATE_DISCONNECTED) {
            val (termState, termErr) = classifyDisconnectState(
                disconnectCode = call.details?.disconnectCause?.code,
                disconnectReason = call.details?.disconnectCause?.reason
                    ?: call.details?.disconnectCause?.label?.toString()
            )
            errorMsg = termErr
            termState
        } else {
            mapTelecomState(telecomState)
        }

        val isHolding = telecomState == Call.STATE_HOLDING

        when (mappedState) {
            CallStateEnum.ACTIVE -> startDurationTimer()
            CallStateEnum.DISCONNECTED,
            CallStateEnum.REJECTED,
            CallStateEnum.FAILED,
            CallStateEnum.IDLE -> stopDurationTimer()
            else -> Unit
        }

        _callState.update {
            it.copy(
                callState = mappedState,
                remoteNumber = rawNumber.ifEmpty { it.remoteNumber },
                remoteDisplayName = callerName.ifEmpty { it.remoteDisplayName },
                isHolding = isHolding,
                supportsInCallControls = inCallServiceRef != null,
                errorMessage = errorMsg
            )
        }
    }

    internal fun classifyDisconnectState(
        disconnectCode: Int?,
        disconnectReason: String?
    ): Pair<CallStateEnum, String?> {
        return when (disconnectCode) {
            DisconnectCause.REJECTED -> CallStateEnum.REJECTED to (disconnectReason?.takeIf { it.isNotBlank() } ?: "Call was rejected.")
            DisconnectCause.ERROR,
            DisconnectCause.RESTRICTED -> CallStateEnum.FAILED to (disconnectReason?.takeIf { it.isNotBlank() } ?: "Call failed to connect.")
            DisconnectCause.BUSY -> CallStateEnum.FAILED to (disconnectReason?.takeIf { it.isNotBlank() } ?: "Line is busy.")
            else -> CallStateEnum.DISCONNECTED to null
        }
    }

    internal fun mapTelecomState(state: Int): CallStateEnum {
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

    private fun scheduleStateReset() {
        resetStateJob?.cancel()
        resetStateJob = scope.launch {
            delay(2500)
            _callState.update {
                ActiveCallState(supportsInCallControls = inCallServiceRef != null)
            }
        }
    }

    /**
     * For unit tests: manually simulate call states.
     */
    fun simulateStateForTest(state: ActiveCallState) {
        resetStateJob?.cancel()
        _callState.value = state
    }

    fun reset() {
        resetStateJob?.cancel()
        resetStateJob = null
        activeTelecomCall = null
        inCallServiceRef = null
        stopDurationTimer()
        _callState.value = ActiveCallState()
    }
}

package com.eve.assistant.calling

import com.eve.assistant.calling.model.ActiveCallState
import kotlinx.coroutines.flow.StateFlow

sealed interface PlaceCallResult {
    data class Success(
        val phoneNumber: String,
        val contactName: String?,
        val confirmedByTelecom: Boolean = true
    ) : PlaceCallResult
    data class PermissionRequired(val permission: String) : PlaceCallResult
    data class Error(val message: String) : PlaceCallResult
    data class EmergencyRedirect(val phoneNumber: String) : PlaceCallResult
}

interface CallManager {
    val activeCallState: StateFlow<ActiveCallState>
    fun isDefaultDialer(): Boolean
    fun hasCallPermission(): Boolean
    fun isEmergencyNumber(number: String): Boolean
    fun placeCall(phoneNumber: String, contactName: String? = null): PlaceCallResult
    fun openDialer(phoneNumber: String? = null)
    fun answerCall(): Boolean
    fun rejectCall(): Boolean
    fun hangUp(): Boolean
    fun setMuted(muted: Boolean): Boolean
    fun setSpeakerOn(speakerOn: Boolean): Boolean
    fun getLastOutgoingNumber(): String?
}

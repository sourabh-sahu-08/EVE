package com.eve.assistant.calling.model

/**
 * Represents a phone number associated with a contact, along with its type (Mobile, Work, Home, etc.).
 */
data class ContactNumber(
    val number: String,
    val typeLabel: String = "Mobile"
) {
    val cleanNumber: String
        get() = number.replace(Regex("""[^\d+]"""), "")
}

/**
 * Represents an individual contact loaded from Android's ContactsContract.
 */
data class ContactEntry(
    val id: String,
    val lookupKey: String = "",
    val displayName: String,
    val numbers: List<ContactNumber>,
    val photoUri: String? = null
)

/**
 * Result of searching for contacts to place a call or answer a query.
 */
sealed interface ContactSearchResult {
    data object NoMatch : ContactSearchResult
    data class SingleMatch(val contact: ContactEntry, val selectedNumber: ContactNumber) : ContactSearchResult
    data class MultipleNumbers(val contact: ContactEntry, val numbers: List<ContactNumber>) : ContactSearchResult
    data class MultipleContacts(val contacts: List<ContactEntry>) : ContactSearchResult
    data object PermissionDenied : ContactSearchResult
}

/**
 * Type of a logged call.
 */
enum class CallType {
    INCOMING,
    OUTGOING,
    MISSED,
    REJECTED,
    BLOCKED,
    UNKNOWN
}

/**
 * Entry in the device call log.
 */
data class CallLogEntry(
    val id: Long,
    val number: String,
    val cachedName: String?,
    val type: CallType,
    val timestampMillis: Long,
    val durationSeconds: Long
)

/**
 * Android Telecom Call states normalized for EVE's UI and voice engine.
 */
enum class CallStateEnum {
    IDLE,
    CONNECTING,
    DIALING,
    RINGING,
    ACTIVE,
    HOLDING,
    DISCONNECTING,
    DISCONNECTED,
    REJECTED,
    FAILED
}

/**
 * Comprehensive state of an active, incoming, or recently ended call session in EVE.
 */
data class ActiveCallState(
    val callState: CallStateEnum = CallStateEnum.IDLE,
    val remoteNumber: String = "",
    val remoteDisplayName: String = "",
    val durationSeconds: Long = 0L,
    val isMuted: Boolean = false,
    val isSpeakerOn: Boolean = false,
    val isHolding: Boolean = false,
    val supportsInCallControls: Boolean = false,
    val errorMessage: String? = null
) {
    val isCallActive: Boolean
        get() = callState in setOf(
            CallStateEnum.CONNECTING,
            CallStateEnum.DIALING,
            CallStateEnum.RINGING,
            CallStateEnum.ACTIVE,
            CallStateEnum.HOLDING
        )

    val isIncomingRinging: Boolean
        get() = callState == CallStateEnum.RINGING

    val isTerminalError: Boolean
        get() = callState == CallStateEnum.FAILED || callState == CallStateEnum.REJECTED
}

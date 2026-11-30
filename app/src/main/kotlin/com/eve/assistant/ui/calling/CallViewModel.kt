package com.eve.assistant.ui.calling

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.eve.assistant.calling.AndroidCallManager
import com.eve.assistant.calling.CallManager
import com.eve.assistant.calling.PlaceCallResult
import com.eve.assistant.calling.model.ActiveCallState
import com.eve.assistant.calling.model.CallLogEntry
import com.eve.assistant.calling.model.ContactEntry
import com.eve.assistant.calling.repository.AndroidCallLogRepository
import com.eve.assistant.calling.repository.AndroidContactRepository
import com.eve.assistant.calling.repository.CallLogRepository
import com.eve.assistant.calling.repository.ContactRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CallManagementUiState(
    val isDefaultDialer: Boolean = false,
    val hasCallPermission: Boolean = false,
    val hasContactsPermission: Boolean = false,
    val hasCallLogPermission: Boolean = false,
    val activeCallState: ActiveCallState = ActiveCallState(),
    val recentCalls: List<CallLogEntry> = emptyList(),
    val contactsList: List<ContactEntry> = emptyList(),
    val searchQuery: String = "",
    val searchResults: List<ContactEntry> = emptyList(),
    val selectedTabIndex: Int = 0, // 0: Recents, 1: Keypad, 2: Contacts
    val dialInput: String = "",
    val statusMessage: String? = null
)

class CallViewModel(
    application: Application,
    private var callManager: CallManager = AndroidCallManager(application),
    private var contactRepository: ContactRepository = AndroidContactRepository(application),
    private var callLogRepository: CallLogRepository = AndroidCallLogRepository(application, contactRepository)
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(CallManagementUiState())
    val uiState: StateFlow<CallManagementUiState> = _uiState.asStateFlow()

    init {
        refreshState()
        observeActiveCall()
    }

    fun setDependencies(
        callManager: CallManager,
        contactRepository: ContactRepository,
        callLogRepository: CallLogRepository
    ) {
        this.callManager = callManager
        this.contactRepository = contactRepository
        this.callLogRepository = callLogRepository
        refreshState()
        observeActiveCall()
    }

    fun refreshState() {
        val isDefault = callManager.isDefaultDialer()
        val hasCall = callManager.hasCallPermission()
        val hasContacts = contactRepository.hasPermission()
        val hasCallLog = callLogRepository.hasPermission()

        val recents = if (hasCallLog) callLogRepository.getRecentCalls(limit = 40) else emptyList()
        val contacts = if (hasContacts) contactRepository.getAllContacts(limit = 100) else emptyList()

        _uiState.update {
            it.copy(
                isDefaultDialer = isDefault,
                hasCallPermission = hasCall,
                hasContactsPermission = hasContacts,
                hasCallLogPermission = hasCallLog,
                recentCalls = recents,
                contactsList = contacts,
                searchResults = if (it.searchQuery.isNotBlank() && hasContacts) {
                    contacts.filter { c -> c.displayName.contains(it.searchQuery, ignoreCase = true) }
                } else contacts
            )
        }
    }

    private fun observeActiveCall() {
        viewModelScope.launch {
            callManager.activeCallState.collect { activeState ->
                _uiState.update { it.copy(activeCallState = activeState) }
                // When call terminates or changes, refresh recent calls
                if (!activeState.isCallActive) {
                    val recents = if (callLogRepository.hasPermission()) {
                        callLogRepository.getRecentCalls(limit = 40)
                    } else emptyList()
                    _uiState.update { it.copy(recentCalls = recents) }
                }
            }
        }
    }

    fun setTabIndex(index: Int) {
        _uiState.update { it.copy(selectedTabIndex = index) }
    }

    fun onDialDigit(digit: String) {
        _uiState.update {
            if (it.dialInput.length < 24) it.copy(dialInput = it.dialInput + digit) else it
        }
    }

    fun onDialBackspace() {
        _uiState.update {
            if (it.dialInput.isNotEmpty()) it.copy(dialInput = it.dialInput.dropLast(1)) else it
        }
    }

    fun onDialClear() {
        _uiState.update { it.copy(dialInput = "") }
    }

    fun setDialInput(number: String) {
        _uiState.update { it.copy(dialInput = number, selectedTabIndex = 1) }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { state ->
            val filtered = if (query.isBlank()) {
                state.contactsList
            } else {
                state.contactsList.filter { c ->
                    c.displayName.contains(query, ignoreCase = true) ||
                        c.numbers.any { n -> n.number.contains(query) }
                }
            }
            state.copy(searchQuery = query, searchResults = filtered)
        }
    }

    fun placeCall(phoneNumber: String, contactName: String? = null) {
        when (val res = callManager.placeCall(phoneNumber, contactName)) {
            is PlaceCallResult.Success -> {
                _uiState.update { it.copy(statusMessage = "Calling ${contactName ?: phoneNumber}...") }
            }
            is PlaceCallResult.EmergencyRedirect -> {
                _uiState.update { it.copy(statusMessage = "Routing to platform emergency dialer.") }
            }
            is PlaceCallResult.PermissionRequired -> {
                _uiState.update { it.copy(statusMessage = "CALL_PHONE permission required.") }
            }
            is PlaceCallResult.Error -> {
                _uiState.update { it.copy(statusMessage = res.message) }
            }
        }
    }

    fun redial() {
        val lastOutgoing = callLogRepository.getLastOutgoingCall()
        val targetNum = lastOutgoing?.number ?: callManager.getLastOutgoingNumber()
        if (targetNum.isNullOrBlank()) {
            _uiState.update { it.copy(statusMessage = "No recent outgoing calls.") }
            return
        }
        placeCall(targetNum, lastOutgoing?.cachedName)
    }

    fun answerCall() {
        callManager.answerCall()
    }

    fun rejectCall() {
        callManager.rejectCall()
    }

    fun hangUp() {
        callManager.hangUp()
    }

    fun toggleMute() {
        val current = _uiState.value.activeCallState.isMuted
        callManager.setMuted(!current)
    }

    fun toggleSpeaker() {
        val current = _uiState.value.activeCallState.isSpeakerOn
        callManager.setSpeakerOn(!current)
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }
}

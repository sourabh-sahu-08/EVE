package com.eve.assistant.ui.calling

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.eve.assistant.calling.AndroidCallManager
import com.eve.assistant.calling.CallManager
import com.eve.assistant.calling.PlaceCallResult
import com.eve.assistant.calling.model.ActiveCallState
import com.eve.assistant.calling.model.CallLogEntry
import com.eve.assistant.calling.model.CallType
import com.eve.assistant.calling.model.ContactEntry
import com.eve.assistant.calling.repository.AndroidCallLogRepository
import com.eve.assistant.calling.repository.AndroidContactRepository
import com.eve.assistant.calling.repository.CallLogRepository
import com.eve.assistant.calling.repository.ContactRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class RecentsFilter(val label: String) {
    ALL("All"),
    MISSED("Missed"),
    OUTGOING("Outgoing"),
    INCOMING("Incoming")
}

data class CallManagementUiState(
    val isDefaultDialer: Boolean = false,
    val hasCallPermission: Boolean = false,
    val hasContactsPermission: Boolean = false,
    val hasCallLogPermission: Boolean = false,
    val activeCallState: ActiveCallState = ActiveCallState(),
    val recentCalls: List<CallLogEntry> = emptyList(),
    val selectedRecentsFilter: RecentsFilter = RecentsFilter.ALL,
    val contactsList: List<ContactEntry> = emptyList(),
    val searchQuery: String = "",
    val searchResults: List<ContactEntry> = emptyList(),
    val selectedTabIndex: Int = 0, // 0: Recents, 1: Keypad, 2: Contacts
    val dialInput: String = "",
    val statusMessage: String? = null,
    val isLoadingData: Boolean = false
)

class CallViewModel @JvmOverloads constructor(
    application: Application,
    private var callManager: CallManager = AndroidCallManager(application),
    private var contactRepository: ContactRepository = AndroidContactRepository(application),
    private var callLogRepository: CallLogRepository = AndroidCallLogRepository(application, contactRepository)
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(CallManagementUiState())
    val uiState: StateFlow<CallManagementUiState> = _uiState.asStateFlow()

    private var refreshJob: Job? = null
    private var recentsRefreshJob: Job? = null
    private var activeCallJob: Job? = null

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

    /**
     * Queries permissions immediately and executes ContentResolver operations
     * on [Dispatchers.IO] to prevent Main-thread ANRs.
     * Cancels any in-flight refresh to prevent duplicate concurrent queries.
     */
    fun refreshState() {
        val isDefault = runCatching { callManager.isDefaultDialer() }.getOrDefault(false)
        val hasCall = runCatching { callManager.hasCallPermission() }.getOrDefault(false)
        val hasContacts = runCatching { contactRepository.hasPermission() }.getOrDefault(false)
        val hasCallLog = runCatching { callLogRepository.hasPermission() }.getOrDefault(false)

        _uiState.update {
            it.copy(
                isDefaultDialer = isDefault,
                hasCallPermission = hasCall,
                hasContactsPermission = hasContacts,
                hasCallLogPermission = hasCallLog,
                isLoadingData = true
            )
        }

        refreshJob?.cancel()
        refreshJob = viewModelScope.launch(Dispatchers.IO) {
            val recents = try {
                if (hasCallLog) callLogRepository.getRecentCalls(limit = 40) else emptyList()
            } catch (e: Exception) {
                emptyList()
            }

            val contacts = try {
                if (hasContacts) contactRepository.getAllContacts(limit = 100) else emptyList()
            } catch (e: Exception) {
                emptyList()
            }

            _uiState.update { current ->
                val filtered = if (current.searchQuery.isNotBlank() && hasContacts) {
                    contacts.filter { c ->
                        c.displayName.contains(current.searchQuery, ignoreCase = true) ||
                            c.numbers.any { n -> n.number.contains(current.searchQuery) }
                    }
                } else contacts

                current.copy(
                    recentCalls = recents,
                    contactsList = contacts,
                    searchResults = filtered,
                    isLoadingData = false
                )
            }
        }
    }

    private fun observeActiveCall() {
        activeCallJob?.cancel()
        activeCallJob = viewModelScope.launch {
            var wasCallActive = false
            callManager.activeCallState.collect { activeState ->
                _uiState.update { it.copy(activeCallState = activeState) }
                // Reload recent calls only when transitioning out of an active call
                if (wasCallActive && !activeState.isCallActive) {
                    loadRecentCallsAsync()
                }
                wasCallActive = activeState.isCallActive
            }
        }
    }

    private fun loadRecentCallsAsync() {
        recentsRefreshJob?.cancel()
        recentsRefreshJob = viewModelScope.launch(Dispatchers.IO) {
            val hasCallLog = callLogRepository.hasPermission()
            val recents = try {
                if (hasCallLog) callLogRepository.getRecentCalls(limit = 40) else emptyList()
            } catch (e: Exception) {
                emptyList()
            }
            _uiState.update { it.copy(recentCalls = recents) }
        }
    }

    fun setTabIndex(index: Int) {
        _uiState.update { it.copy(selectedTabIndex = index) }
    }

    fun setRecentsFilter(filter: RecentsFilter) {
        _uiState.update { it.copy(selectedRecentsFilter = filter) }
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
                val label = contactName ?: phoneNumber
                val msg = if (res.confirmedByTelecom) "Calling $label..." else "Call request sent for $label."
                _uiState.update { it.copy(statusMessage = msg) }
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
        viewModelScope.launch(Dispatchers.IO) {
            val lastOutgoing = try {
                callLogRepository.getLastOutgoingCall()
            } catch (e: Exception) {
                null
            }
            val targetNum = lastOutgoing?.number ?: callManager.getLastOutgoingNumber()
            if (targetNum.isNullOrBlank()) {
                _uiState.update { it.copy(statusMessage = "No recent outgoing calls.") }
                return@launch
            }
            withContext(Dispatchers.Main) {
                placeCall(targetNum, lastOutgoing?.cachedName)
            }
        }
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

    override fun onCleared() {
        refreshJob?.cancel()
        recentsRefreshJob?.cancel()
        activeCallJob?.cancel()
        super.onCleared()
    }
}

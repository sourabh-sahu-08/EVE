package com.eve.assistant.ui.sms

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.eve.assistant.calling.model.ContactEntry
import com.eve.assistant.calling.model.ContactSearchResult
import com.eve.assistant.calling.repository.AndroidContactRepository
import com.eve.assistant.calling.repository.ContactRepository
import com.eve.assistant.tools.AndroidSmsLauncher
import com.eve.assistant.tools.SmsLauncher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SmsAssistanceUiState(
    val hasContactsPermission: Boolean = false,
    val recipientQuery: String = "",
    val selectedRecipientName: String = "",
    val selectedPhoneNumber: String = "",
    val messageBody: String = "",
    val matchingContacts: List<ContactEntry> = emptyList(),
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

class SmsAssistanceViewModel @JvmOverloads constructor(
    application: Application,
    private var contactRepository: ContactRepository = AndroidContactRepository(application),
    private var smsLauncher: SmsLauncher = AndroidSmsLauncher(application)
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(SmsAssistanceUiState())
    val uiState: StateFlow<SmsAssistanceUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null

    init {
        refreshPermissions()
    }

    fun refreshPermissions() {
        val hasContacts = runCatching { contactRepository.hasPermission() }.getOrDefault(false)
        _uiState.update { it.copy(hasContactsPermission = hasContacts) }
    }

    fun prefill(contactName: String, phoneNumber: String) {
        _uiState.update {
            it.copy(
                selectedRecipientName = contactName,
                selectedPhoneNumber = phoneNumber,
                recipientQuery = if (contactName.isNotBlank()) contactName else phoneNumber,
                matchingContacts = emptyList(),
                errorMessage = null
            )
        }
    }

    fun onRecipientQueryChanged(query: String) {
        _uiState.update {
            it.copy(
                recipientQuery = query,
                selectedPhoneNumber = if (query.replace(Regex("""[\s\-()+]"""), "").all { c -> c.isDigit() } && query.count { c -> c.isDigit() } >= 3) {
                    query.trim()
                } else {
                    it.selectedPhoneNumber
                },
                errorMessage = null
            )
        }
        searchContacts(query)
    }

    private fun searchContacts(query: String) {
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.length < 2 || !contactRepository.hasPermission()) {
            _uiState.update { it.copy(matchingContacts = emptyList()) }
            return
        }
        searchJob = viewModelScope.launch(Dispatchers.IO) {
            val matches = when (val res = contactRepository.searchByName(trimmed)) {
                is ContactSearchResult.SingleMatch -> listOf(res.contact)
                is ContactSearchResult.MultipleNumbers -> listOf(res.contact)
                is ContactSearchResult.MultipleContacts -> res.contacts
                ContactSearchResult.NoMatch, ContactSearchResult.PermissionDenied -> emptyList()
            }
            _uiState.update { it.copy(matchingContacts = matches) }
        }
    }

    fun selectNumber(contactName: String, number: String) {
        _uiState.update {
            it.copy(
                selectedRecipientName = contactName,
                selectedPhoneNumber = number,
                recipientQuery = "$contactName ($number)",
                matchingContacts = emptyList(),
                errorMessage = null
            )
        }
    }

    fun onMessageBodyChanged(body: String) {
        _uiState.update { it.copy(messageBody = body, errorMessage = null) }
    }

    fun openInMessagesApp() {
        val number = _uiState.value.selectedPhoneNumber.trim()
        if (number.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Please select a contact number or enter a valid phone number.") }
            return
        }
        val res = smsLauncher.openSmsComposer(number, _uiState.value.messageBody.trim())
        _uiState.update {
            it.copy(
                statusMessage = if (res.success) res.message else null,
                errorMessage = if (!res.success) res.message else null
            )
        }
    }

    override fun onCleared() {
        searchJob?.cancel()
        super.onCleared()
    }
}

package com.eve.assistant.ui.contacts

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.eve.assistant.calling.AndroidCallManager
import com.eve.assistant.calling.CallManager
import com.eve.assistant.calling.PlaceCallResult
import com.eve.assistant.calling.model.ContactEntry
import com.eve.assistant.calling.repository.AndroidContactRepository
import com.eve.assistant.calling.repository.ContactRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ContactsUiState(
    val hasContactsPermission: Boolean = false,
    val isLoading: Boolean = false,
    val searchQuery: String = "",
    val allContacts: List<ContactEntry> = emptyList(),
    val filteredContacts: List<ContactEntry> = emptyList(),
    val duplicateNames: Set<String> = emptySet(),
    val statusMessage: String? = null
)

class ContactsViewModel @JvmOverloads constructor(
    application: Application,
    private var contactRepository: ContactRepository = AndroidContactRepository(application),
    private var callManager: CallManager = AndroidCallManager(application)
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(ContactsUiState())
    val uiState: StateFlow<ContactsUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null

    init {
        refresh()
    }

    fun refresh() {
        val granted = runCatching { contactRepository.hasPermission() }.getOrDefault(false)
        if (!granted) {
            _uiState.update {
                it.copy(
                    hasContactsPermission = false,
                    isLoading = false,
                    allContacts = emptyList(),
                    filteredContacts = emptyList(),
                    duplicateNames = emptySet()
                )
            }
            return
        }

        loadJob?.cancel()
        _uiState.update { it.copy(hasContactsPermission = true, isLoading = true) }
        loadJob = viewModelScope.launch(Dispatchers.IO) {
            val loaded = runCatching { contactRepository.getAllContacts(limit = 250) }.getOrDefault(emptyList())
            val counts = loaded.groupingBy { it.displayName.lowercase() }.eachCount()
            val duplicates = counts.filterValues { it > 1 }.keys
            val query = _uiState.value.searchQuery
            val filtered = filterList(loaded, query)

            _uiState.update {
                it.copy(
                    isLoading = false,
                    allContacts = loaded,
                    filteredContacts = filtered,
                    duplicateNames = duplicates
                )
            }
        }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { current ->
            current.copy(
                searchQuery = query,
                filteredContacts = filterList(current.allContacts, query)
            )
        }
    }

    fun callNumber(number: String, displayName: String) {
        val msg = when (val res = callManager.placeCall(number, displayName)) {
            is PlaceCallResult.Success -> "Requested Android to call $displayName ($number)."
            is PlaceCallResult.EmergencyRedirect -> "Routing emergency call to system dialer."
            is PlaceCallResult.PermissionRequired -> "CALL_PHONE permission is required to place calls."
            is PlaceCallResult.Error -> res.message
        }
        _uiState.update { it.copy(statusMessage = msg) }
    }

    private fun filterList(list: List<ContactEntry>, query: String): List<ContactEntry> {
        val q = query.trim()
        if (q.isEmpty()) return list
        return list.filter { c ->
            c.displayName.contains(q, ignoreCase = true) ||
                c.numbers.any { n -> n.number.contains(q) }
        }
    }

    override fun onCleared() {
        loadJob?.cancel()
        super.onCleared()
    }
}

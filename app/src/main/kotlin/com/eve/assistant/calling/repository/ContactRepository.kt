package com.eve.assistant.calling.repository

import com.eve.assistant.calling.model.ContactEntry
import com.eve.assistant.calling.model.ContactSearchResult

interface ContactRepository {
    fun hasPermission(): Boolean
    fun searchByName(query: String): ContactSearchResult
    fun getAllContacts(limit: Int = 100): List<ContactEntry>
    fun getContactByNumber(phoneNumber: String): ContactEntry?
}

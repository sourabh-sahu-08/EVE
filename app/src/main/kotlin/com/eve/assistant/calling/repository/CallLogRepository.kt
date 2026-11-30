package com.eve.assistant.calling.repository

import com.eve.assistant.calling.model.CallLogEntry

interface CallLogRepository {
    fun hasPermission(): Boolean
    fun getRecentCalls(limit: Int = 30): List<CallLogEntry>
    fun getLastOutgoingCall(): CallLogEntry?
}

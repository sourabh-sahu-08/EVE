package com.eve.assistant.calling.repository

import com.eve.assistant.calling.model.CallLogEntry
import com.eve.assistant.calling.model.CallType

interface CallLogRepository {
    fun hasPermission(): Boolean
    fun getRecentCalls(limit: Int = 30): List<CallLogEntry>
    fun getLastOutgoingCall(): CallLogEntry?

    fun getCallsInRange(
        startMillis: Long,
        endMillis: Long,
        typeFilter: CallType? = null,
        limit: Int = 200
    ): List<CallLogEntry> {
        if (!hasPermission()) return emptyList()
        return getRecentCalls(limit)
            .filter { it.timestampMillis in startMillis until endMillis }
            .filter { typeFilter == null || it.type == typeFilter }
    }
}

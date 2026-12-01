package com.eve.assistant.calling.repository

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.CallLog
import androidx.core.content.ContextCompat
import com.eve.assistant.calling.model.CallLogEntry
import com.eve.assistant.calling.model.CallType

class AndroidCallLogRepository(
    private val context: Context,
    private val contactRepository: ContactRepository? = null
) : CallLogRepository {

    override fun hasPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALL_LOG
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun getRecentCalls(limit: Int): List<CallLogEntry> {
        if (!hasPermission()) return emptyList()

        val entries = mutableListOf<CallLogEntry>()
        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION
        )

        val sortOrder = "${CallLog.Calls.DATE} DESC"

        try {
            val cursor: Cursor? = context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                null,
                null,
                sortOrder
            )

            cursor?.use { c ->
                val idIdx = c.getColumnIndex(CallLog.Calls._ID)
                val numIdx = c.getColumnIndex(CallLog.Calls.NUMBER)
                val nameIdx = c.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val typeIdx = c.getColumnIndex(CallLog.Calls.TYPE)
                val dateIdx = c.getColumnIndex(CallLog.Calls.DATE)
                val durIdx = c.getColumnIndex(CallLog.Calls.DURATION)

                while (c.moveToNext() && entries.size < limit) {
                    val id = if (idIdx >= 0) c.getLong(idIdx) else 0L
                    val rawNum = if (numIdx >= 0) c.getString(numIdx) ?: "" else ""
                    var cachedName = if (nameIdx >= 0) c.getString(nameIdx) else null
                    val rawType = if (typeIdx >= 0) c.getInt(typeIdx) else 0
                    val date = if (dateIdx >= 0) c.getLong(dateIdx) else 0L
                    val duration = if (durIdx >= 0) c.getLong(durIdx) else 0L

                    if (rawNum.isBlank()) continue

                    // If cached name is not present in call log, attempt resolution via ContactRepository
                    if (cachedName.isNullOrBlank() && contactRepository != null) {
                        cachedName = contactRepository.getContactByNumber(rawNum)?.displayName
                    }

                    val callType = mapCallType(rawType)

                    entries.add(
                        CallLogEntry(
                            id = id,
                            number = rawNum,
                            cachedName = cachedName,
                            type = callType,
                            timestampMillis = date,
                            durationSeconds = duration
                        )
                    )
                }
            }
        } catch (e: Exception) {
            return emptyList()
        }

        return entries
    }

    override fun getLastOutgoingCall(): CallLogEntry? {
        if (!hasPermission()) return null

        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION
        )

        val selection = "${CallLog.Calls.TYPE} = ?"
        val selectionArgs = arrayOf(CallLog.Calls.OUTGOING_TYPE.toString())
        val sortOrder = "${CallLog.Calls.DATE} DESC"

        try {
            val cursor: Cursor? = context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )

            cursor?.use { c ->
                if (c.moveToFirst()) {
                    val idIdx = c.getColumnIndex(CallLog.Calls._ID)
                    val numIdx = c.getColumnIndex(CallLog.Calls.NUMBER)
                    val nameIdx = c.getColumnIndex(CallLog.Calls.CACHED_NAME)
                    val rawType = c.getInt(c.getColumnIndexOrThrow(CallLog.Calls.TYPE))
                    val date = c.getLong(c.getColumnIndexOrThrow(CallLog.Calls.DATE))
                    val duration = c.getLong(c.getColumnIndexOrThrow(CallLog.Calls.DURATION))

                    val id = if (idIdx >= 0) c.getLong(idIdx) else 0L
                    val rawNum = if (numIdx >= 0) c.getString(numIdx) ?: "" else ""
                    var cachedName = if (nameIdx >= 0) c.getString(nameIdx) else null

                    if (cachedName.isNullOrBlank() && contactRepository != null) {
                        cachedName = contactRepository.getContactByNumber(rawNum)?.displayName
                    }

                    return CallLogEntry(
                        id = id,
                        number = rawNum,
                        cachedName = cachedName,
                        type = mapCallType(rawType),
                        timestampMillis = date,
                        durationSeconds = duration
                    )
                }
            }
        } catch (e: Exception) {
            return null
        }

        return null
    }

    override fun getCallsInRange(
        startMillis: Long,
        endMillis: Long,
        typeFilter: CallType?,
        limit: Int
    ): List<CallLogEntry> {
        if (!hasPermission()) return emptyList()

        val entries = mutableListOf<CallLogEntry>()
        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION
        )

        val selectionParts = mutableListOf(
            "${CallLog.Calls.DATE} >= ?",
            "${CallLog.Calls.DATE} < ?"
        )
        val args = mutableListOf(startMillis.toString(), endMillis.toString())

        if (typeFilter != null) {
            val androidType = toAndroidCallType(typeFilter)
            if (androidType != null) {
                selectionParts.add("${CallLog.Calls.TYPE} = ?")
                args.add(androidType.toString())
            }
        }

        val sortOrder = "${CallLog.Calls.DATE} DESC"

        try {
            val cursor: Cursor? = context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                selectionParts.joinToString(" AND "),
                args.toTypedArray(),
                sortOrder
            )

            cursor?.use { c ->
                val idIdx = c.getColumnIndex(CallLog.Calls._ID)
                val numIdx = c.getColumnIndex(CallLog.Calls.NUMBER)
                val nameIdx = c.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val typeIdx = c.getColumnIndex(CallLog.Calls.TYPE)
                val dateIdx = c.getColumnIndex(CallLog.Calls.DATE)
                val durIdx = c.getColumnIndex(CallLog.Calls.DURATION)

                while (c.moveToNext() && entries.size < limit) {
                    val id = if (idIdx >= 0) c.getLong(idIdx) else 0L
                    val rawNum = if (numIdx >= 0) c.getString(numIdx) ?: "" else ""
                    var cachedName = if (nameIdx >= 0) c.getString(nameIdx) else null
                    val rawType = if (typeIdx >= 0) c.getInt(typeIdx) else 0
                    val date = if (dateIdx >= 0) c.getLong(dateIdx) else 0L
                    val duration = if (durIdx >= 0) c.getLong(durIdx) else 0L

                    if (rawNum.isBlank()) continue

                    if (cachedName.isNullOrBlank() && contactRepository != null) {
                        cachedName = contactRepository.getContactByNumber(rawNum)?.displayName
                    }

                    entries.add(
                        CallLogEntry(
                            id = id,
                            number = rawNum,
                            cachedName = cachedName,
                            type = mapCallType(rawType),
                            timestampMillis = date,
                            durationSeconds = duration
                        )
                    )
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }

        return entries
    }

    private fun mapCallType(type: Int): CallType {
        return when (type) {
            CallLog.Calls.INCOMING_TYPE -> CallType.INCOMING
            CallLog.Calls.OUTGOING_TYPE -> CallType.OUTGOING
            CallLog.Calls.MISSED_TYPE -> CallType.MISSED
            CallLog.Calls.REJECTED_TYPE -> CallType.REJECTED
            CallLog.Calls.BLOCKED_TYPE -> CallType.BLOCKED
            else -> CallType.UNKNOWN
        }
    }

    private fun toAndroidCallType(type: CallType): Int? = when (type) {
        CallType.INCOMING -> CallLog.Calls.INCOMING_TYPE
        CallType.OUTGOING -> CallLog.Calls.OUTGOING_TYPE
        CallType.MISSED -> CallLog.Calls.MISSED_TYPE
        CallType.REJECTED -> CallLog.Calls.REJECTED_TYPE
        CallType.BLOCKED -> CallLog.Calls.BLOCKED_TYPE
        CallType.UNKNOWN -> null
    }
}

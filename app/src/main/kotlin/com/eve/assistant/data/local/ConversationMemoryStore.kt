package com.eve.assistant.data.local

import android.content.Context
import androidx.core.content.edit
import com.eve.assistant.data.model.ChatMessage
import com.eve.assistant.ui.history.HistorySession
import org.json.JSONArray
import org.json.JSONObject

private const val PREFS_NAME = "eve_conversation_memory"
private const val KEY_SESSIONS = "sessions_json"
private const val MAX_SESSIONS = 50

/**
 * Local privacy-first persistence abstraction for EVE conversation history.
 */
interface ConversationMemoryStore {
    fun loadSessions(): List<HistorySession>
    fun appendSession(session: HistorySession)
    fun toggleFavorite(sessionId: String): List<HistorySession>
    fun updateSession(session: HistorySession): List<HistorySession>
    fun deleteSession(sessionId: String): List<HistorySession>
    fun clearAll()
    fun toPromptHistory(maxPairs: Int = 10): List<ChatMessage>
    fun exportAsText(): String
}

class InMemoryConversationMemoryStore : ConversationMemoryStore {
    private val sessions = mutableListOf<HistorySession>()

    override fun loadSessions(): List<HistorySession> = sessions.toList()

    override fun appendSession(session: HistorySession) {
        sessions.add(0, session)
        if (sessions.size > MAX_SESSIONS) {
            sessions.subList(MAX_SESSIONS, sessions.size).clear()
        }
    }

    override fun toggleFavorite(sessionId: String): List<HistorySession> {
        for (i in sessions.indices) {
            val s = sessions[i]
            if (s.id == sessionId) {
                sessions[i] = s.copy(isFavorite = !s.isFavorite)
                break
            }
        }
        return sessions.toList()
    }

    override fun updateSession(session: HistorySession): List<HistorySession> {
        val index = sessions.indexOfFirst { it.id == session.id }
        if (index >= 0) sessions[index] = session
        return sessions.toList()
    }

    override fun deleteSession(sessionId: String): List<HistorySession> {
        sessions.removeAll { it.id == sessionId }
        return sessions.toList()
    }

    override fun clearAll() {
        sessions.clear()
    }

    override fun toPromptHistory(maxPairs: Int): List<ChatMessage> {
        return sessions.take(maxPairs).reversed().flatMap { session ->
            listOf(
                ChatMessage(role = "user", content = session.userQuery),
                ChatMessage(role = "assistant", content = session.eveResponse)
            )
        }
    }

    override fun exportAsText(): String = sessions.asReversed().joinToString("\n\n") { session ->
        "[${session.timestamp}]\nYou: ${session.userQuery}\nEVE: ${session.eveResponse}"
    }
}

class SharedPreferencesConversationMemoryStore(context: Context) : ConversationMemoryStore {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadSessions(): List<HistorySession> {
        val raw = prefs.getString(KEY_SESSIONS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        HistorySession(
                            id = obj.getString("id"),
                            userQuery = obj.getString("userQuery"),
                            eveResponse = obj.getString("eveResponse"),
                            timestamp = obj.getString("timestamp"),
                            isFavorite = obj.optBoolean("isFavorite", false),
                            createdAtEpochMs = obj.optLong("createdAtEpochMs", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    override fun appendSession(session: HistorySession) {
        val updated = (listOf(session) + loadSessions()).take(MAX_SESSIONS)
        saveSessions(updated)
    }

    override fun toggleFavorite(sessionId: String): List<HistorySession> {
        val updated = loadSessions().map {
            if (it.id == sessionId) it.copy(isFavorite = !it.isFavorite) else it
        }
        saveSessions(updated)
        return updated
    }

    override fun updateSession(session: HistorySession): List<HistorySession> {
        val updated = loadSessions().map { if (it.id == session.id) session else it }
        saveSessions(updated)
        return updated
    }

    override fun deleteSession(sessionId: String): List<HistorySession> {
        val updated = loadSessions().filterNot { it.id == sessionId }
        saveSessions(updated)
        return updated
    }

    override fun clearAll() {
        prefs.edit { remove(KEY_SESSIONS) }
    }

    override fun toPromptHistory(maxPairs: Int): List<ChatMessage> {
        return loadSessions().take(maxPairs).reversed().flatMap { session ->
            listOf(
                ChatMessage(role = "user", content = session.userQuery),
                ChatMessage(role = "assistant", content = session.eveResponse)
            )
        }
    }

    override fun exportAsText(): String = loadSessions().asReversed().joinToString("\n\n") { session ->
        "[${session.timestamp}]\nYou: ${session.userQuery}\nEVE: ${session.eveResponse}"
    }

    private fun saveSessions(sessions: List<HistorySession>) {
        val arr = JSONArray()
        for (s in sessions) {
            arr.put(
                JSONObject().apply {
                    put("id", s.id)
                    put("userQuery", s.userQuery)
                    put("eveResponse", s.eveResponse)
                    put("timestamp", s.timestamp)
                    put("isFavorite", s.isFavorite)
                    put("createdAtEpochMs", s.createdAtEpochMs)
                }
            )
        }
        prefs.edit { putString(KEY_SESSIONS, arr.toString()) }
    }
}

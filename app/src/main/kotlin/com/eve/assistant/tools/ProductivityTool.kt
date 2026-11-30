package com.eve.assistant.tools

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class LocalNote(
    val id: String,
    val content: String,
    val createdAt: String
)

interface NotesStore {
    fun getAll(): List<LocalNote>
    fun add(content: String): LocalNote
    fun clear()
}

private const val NOTES_PREFS = "eve_notes_prefs"
private const val KEY_NOTES_JSON = "notes_json"
private const val MAX_NOTES = 50

class SharedPreferencesNotesStore(context: Context) : NotesStore {

    private val prefs = context.applicationContext
        .getSharedPreferences(NOTES_PREFS, Context.MODE_PRIVATE)

    override fun getAll(): List<LocalNote> {
        val raw = prefs.getString(KEY_NOTES_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        LocalNote(
                            id = obj.getString("id"),
                            content = obj.getString("content"),
                            createdAt = obj.optString("createdAt", "")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    override fun add(content: String): LocalNote {
        val timestamp = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date())
        val note = LocalNote(
            id = UUID.randomUUID().toString(),
            content = content.trim(),
            createdAt = timestamp
        )
        val updated = (listOf(note) + getAll()).take(MAX_NOTES)
        val arr = JSONArray()
        for (item in updated) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("content", item.content)
                    put("createdAt", item.createdAt)
                }
            )
        }
        prefs.edit { putString(KEY_NOTES_JSON, arr.toString()) }
        return note
    }

    override fun clear() {
        prefs.edit { remove(KEY_NOTES_JSON) }
    }
}

class InMemoryNotesStore : NotesStore {
    private val notes = mutableListOf<LocalNote>()

    override fun getAll(): List<LocalNote> = notes.toList()

    override fun add(content: String): LocalNote {
        val note = LocalNote(
            id = UUID.randomUUID().toString(),
            content = content.trim(),
            createdAt = "Now"
        )
        notes.add(0, note)
        if (notes.size > MAX_NOTES) notes.removeAt(notes.lastIndex)
        return note
    }

    override fun clear() {
        notes.clear()
    }
}

/**
 * On-device productivity tool for private notes and reminders stored locally in SharedPreferences.
 */
class ProductivityTool(private val store: NotesStore) {

    fun saveNote(content: String): ToolResult {
        val clean = content.trim()
        if (clean.isEmpty()) {
            return ToolResult(
                handled = true,
                toolId = "save_note",
                spokenResponse = "What would you like me to remember?"
            )
        }
        val saved = store.add(clean)
        return ToolResult(
            handled = true,
            toolId = "save_note",
            spokenResponse = "Got it. I saved a note: ${saved.content}."
        )
    }

    fun listNotes(): ToolResult {
        val all = store.getAll()
        if (all.isEmpty()) {
            return ToolResult(
                handled = true,
                toolId = "list_notes",
                spokenResponse = "You have no saved notes or reminders."
            )
        }
        val preview = all.take(5).mapIndexed { idx, note -> "${idx + 1}: ${note.content}" }.joinToString(". ")
        val extra = if (all.size > 5) " Plus ${all.size - 5} more." else ""
        return ToolResult(
            handled = true,
            toolId = "list_notes",
            spokenResponse = "You have ${all.size} saved ${if (all.size == 1) "note" else "notes"}. $preview.$extra"
        )
    }

    fun clearNotes(): ToolResult {
        store.clear()
        return ToolResult(
            handled = true,
            toolId = "clear_notes",
            spokenResponse = "All your local notes have been cleared."
        )
    }
}

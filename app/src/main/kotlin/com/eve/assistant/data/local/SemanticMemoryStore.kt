package com.eve.assistant.data.local

import android.content.Context
import androidx.core.content.edit
import com.eve.assistant.data.model.ChatMessage
import org.json.JSONArray
import java.util.UUID

data class SemanticMemory(val id: String, val text: String)

interface SemanticMemoryStore {
    fun all(): List<SemanticMemory>
    fun save(text: String): SemanticMemory
    fun edit(id: String, text: String)
    fun delete(id: String)
    fun clear()
    fun relevant(query: String, limit: Int = 5): List<SemanticMemory>
    fun exportText(): String
}

class SharedPreferencesSemanticMemoryStore(context: Context) : SemanticMemoryStore {
    private val prefs = context.applicationContext.getSharedPreferences("eve_semantic_memory", Context.MODE_PRIVATE)
    @Synchronized override fun all(): List<SemanticMemory> = runCatching {
        val a = JSONArray(prefs.getString("items", "[]"))
        (0 until a.length()).map { i -> val o = a.getJSONObject(i); SemanticMemory(o.getString("id"), o.getString("text")) }
    }.getOrDefault(emptyList())
    private fun put(items: List<SemanticMemory>) { val a = JSONArray(); items.forEach { a.put(org.json.JSONObject().put("id", it.id).put("text", it.text)) }; prefs.edit { putString("items", a.toString()) } }
    @Synchronized override fun save(text: String): SemanticMemory { require(text.isNotBlank()); val m=SemanticMemory(UUID.randomUUID().toString(), text.trim()); put(listOf(m)+all()); return m }
    @Synchronized override fun edit(id: String, text: String) { require(text.isNotBlank()); put(all().map { if(it.id==id) it.copy(text=text.trim()) else it }) }
    @Synchronized override fun delete(id: String) { put(all().filterNot { it.id==id }) }
    @Synchronized override fun clear() { prefs.edit { remove("items") } }
    override fun relevant(query: String, limit: Int): List<SemanticMemory> {
        val terms = query.lowercase().split(Regex("\\W+")).filter { it.length > 2 }.toSet()
        return all().map { m -> m to m.text.lowercase().split(Regex("\\W+")).toSet().intersect(terms).size }
            .filter { it.second > 0 }.sortedByDescending { it.second }.take(limit).map { it.first }
    }
    override fun exportText(): String = all().joinToString("\n") { "- ${it.text}" }
}

package com.eve.assistant.data.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.content.edit
import org.json.JSONArray
import java.util.Locale
import java.util.UUID

enum class MemoryCategory(val displayName: String) {
    PREFERENCES("Personal Preferences"),
    PROJECTS("Projects"),
    WORK_STUDIES("Work & Studies"),
    PEOPLE("People & Relationships"),
    GOALS("Goals"),
    ROUTINES("Routines"),
    GENERAL("General Facts");

    companion object {
        fun fromString(raw: String?): MemoryCategory {
            if (raw.isNullOrBlank()) return GENERAL
            return entries.firstOrNull {
                it.name.equals(raw, ignoreCase = true) ||
                    it.displayName.equals(raw, ignoreCase = true)
            } ?: GENERAL
        }

        fun inferFromText(text: String): MemoryCategory {
            val q = text.lowercase(Locale.US)
            return when {
                q.contains("prefer") || q.contains("favorite") || q.contains("favourite") ||
                    q.contains("dark mode") || q.contains("short answer") || q.contains("like ") -> PREFERENCES
                q.contains("project") || q.contains("app ") || q.contains("repo") || q.contains("eve") -> PROJECTS
                q.contains("study") || q.contains("exam") || q.contains("assignment") ||
                    q.contains("work") || q.contains("college") || q.contains("course") -> WORK_STUDIES
                q.contains("mother") || q.contains("father") || q.contains("mom") ||
                    q.contains("dad") || q.contains("friend") || q.contains("sister") ||
                    q.contains("brother") || q.contains("wife") || q.contains("boss") -> PEOPLE
                q.contains("goal") || q.contains("target") || q.contains("aim") || q.contains("plan to") -> GOALS
                q.contains("every ") || q.contains("routine") || q.contains("daily") || q.contains("morning") -> ROUTINES
                else -> GENERAL
            }
        }
    }
}

data class SemanticMemory(
    val id: String,
    val text: String,
    val category: MemoryCategory = MemoryCategory.GENERAL,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = createdAtEpochMs,
    val lastAccessedEpochMs: Long = createdAtEpochMs,
    val expiresAtEpochMs: Long? = null,
    val importanceScore: Int = 3, // 1..5
    val isUserApproved: Boolean = true,
    val sourceConversationRef: String? = null
) {
    fun isExpired(nowMillis: Long): Boolean = expiresAtEpochMs != null && nowMillis >= expiresAtEpochMs
}

data class MemoryRecordRow(
    val id: String,
    val encryptedContent: String,
    val category: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val lastAccessedEpochMs: Long,
    val expiresAtEpochMs: Long?,
    val importanceScore: Int,
    val isUserApproved: Boolean,
    val encryptedSourceRef: String?
)

interface MemoryRecordStorage {
    fun readAllRows(): List<MemoryRecordRow>
    fun upsertRow(row: MemoryRecordRow)
    fun deleteRow(id: String)
    fun clearAll()
}

/**
 * Prevents storing raw passwords, API keys, OAuth/Bearer tokens, card numbers, PINs, or OTPs.
 */
object SensitiveMemoryGuard {
    private val BLOCKED_PATTERNS = listOf(
        Regex("""\b(?:password|passcode|pin\s+is|cvv|otp|secret\s+key|private\s+key)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:api[_\s-]?key|access[_\s-]?token|auth[_\s-]?token|bearer)\s*[:=]?\s*[A-Za-z0-9_\-]{8,}""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:sk-|gsk_|AIza|ghp_|xox[baprs]-)[A-Za-z0-9_\-]{10,}"""),
        Regex("""\b\d{4}[\s-]?\d{4}[\s-]?\d{4}[\s-]?\d{4}\b"""),
        Regex("""\b(?:bank\s+account|account\s+number|ifsc)\b""", RegexOption.IGNORE_CASE)
    )

    fun isSensitive(text: String): Boolean = BLOCKED_PATTERNS.any { it.containsMatchIn(text) }
}

interface SemanticMemoryStore {
    fun all(): List<SemanticMemory>
    fun save(text: String): SemanticMemory
    fun saveStructured(
        text: String,
        category: MemoryCategory = MemoryCategory.inferFromText(text),
        importanceScore: Int = 3,
        expiresAtEpochMs: Long? = null,
        sourceConversationRef: String? = null,
        isUserApproved: Boolean = true
    ): SemanticMemory = save(text)

    fun edit(id: String, text: String) {
        updateStructured(id = id, text = text)
    }

    fun updateStructured(
        id: String,
        text: String,
        category: MemoryCategory? = null,
        importanceScore: Int? = null,
        expiresAtEpochMs: Long? = null,
        clearExpiration: Boolean = false
    ): Boolean = false

    fun delete(id: String)
    fun clear()
    fun search(query: String, category: MemoryCategory? = null): List<SemanticMemory> =
        relevant(query, limit = 20).let { if (category == null) it else it.filter { m -> m.category == category } }

    fun relevant(query: String, limit: Int = 5): List<SemanticMemory>
    fun exportText(): String
    fun hasKeyError(): Boolean = false
}

/**
 * Encrypted, structured personal memory engine supporting categories, importance ranking,
 * expiration handling, sensitive-data blocking, and resilient Keystore error recovery.
 */
class EncryptedSemanticMemoryStore(
    private val storage: MemoryRecordStorage,
    private val cipher: MemoryCipher,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) : SemanticMemoryStore {

    @Volatile
    private var keyDecryptionErrorDetected: Boolean = false

    override fun hasKeyError(): Boolean = keyDecryptionErrorDetected

    @Synchronized
    override fun all(): List<SemanticMemory> {
        val now = clockMs()
        var encounteredKeyError = false
        val items = storage.readAllRows().mapNotNull { row ->
            val decryptedText = when (val res = cipher.decrypt(row.encryptedContent)) {
                is DecryptResult.Success -> res.plaintext
                is DecryptResult.KeyError -> {
                    encounteredKeyError = true
                    return@mapNotNull null
                }
            }
            val decryptedSource = row.encryptedSourceRef?.let { enc ->
                when (val res = cipher.decrypt(enc)) {
                    is DecryptResult.Success -> res.plaintext
                    is DecryptResult.KeyError -> null
                }
            }
            val memory = SemanticMemory(
                id = row.id,
                text = decryptedText,
                category = MemoryCategory.fromString(row.category),
                createdAtEpochMs = row.createdAtEpochMs,
                updatedAtEpochMs = row.updatedAtEpochMs,
                lastAccessedEpochMs = row.lastAccessedEpochMs,
                expiresAtEpochMs = row.expiresAtEpochMs,
                importanceScore = row.importanceScore.coerceIn(1, 5),
                isUserApproved = row.isUserApproved,
                sourceConversationRef = decryptedSource
            )
            if (memory.isExpired(now)) null else memory
        }.sortedByDescending { it.updatedAtEpochMs }

        keyDecryptionErrorDetected = encounteredKeyError
        return items
    }

    @Synchronized
    override fun save(text: String): SemanticMemory {
        return saveStructured(text = text)
    }

    @Synchronized
    override fun saveStructured(
        text: String,
        category: MemoryCategory,
        importanceScore: Int,
        expiresAtEpochMs: Long?,
        sourceConversationRef: String?,
        isUserApproved: Boolean
    ): SemanticMemory {
        val clean = text.trim()
        require(clean.isNotEmpty()) { "Memory content cannot be empty." }
        require(!SensitiveMemoryGuard.isSensitive(clean)) {
            "EVE refuses to store passwords, API keys, tokens, or financial account numbers in memory."
        }
        val now = clockMs()
        val memory = SemanticMemory(
            id = UUID.randomUUID().toString(),
            text = clean,
            category = category,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            lastAccessedEpochMs = now,
            expiresAtEpochMs = expiresAtEpochMs,
            importanceScore = importanceScore.coerceIn(1, 5),
            isUserApproved = isUserApproved,
            sourceConversationRef = sourceConversationRef?.trim()?.takeIf { it.isNotEmpty() }
        )
        storage.upsertRow(toRow(memory))
        return memory
    }

    @Synchronized
    override fun updateStructured(
        id: String,
        text: String,
        category: MemoryCategory?,
        importanceScore: Int?,
        expiresAtEpochMs: Long?,
        clearExpiration: Boolean
    ): Boolean {
        val clean = text.trim()
        require(clean.isNotEmpty()) { "Memory content cannot be empty." }
        require(!SensitiveMemoryGuard.isSensitive(clean)) {
            "EVE refuses to store passwords, API keys, tokens, or financial account numbers in memory."
        }
        val existing = all().firstOrNull { it.id == id } ?: return false
        val now = clockMs()
        val updated = existing.copy(
            text = clean,
            category = category ?: existing.category,
            importanceScore = importanceScore?.coerceIn(1, 5) ?: existing.importanceScore,
            expiresAtEpochMs = if (clearExpiration) null else (expiresAtEpochMs ?: existing.expiresAtEpochMs),
            updatedAtEpochMs = now
        )
        storage.upsertRow(toRow(updated))
        return true
    }

    @Synchronized
    override fun delete(id: String) {
        storage.deleteRow(id)
    }

    @Synchronized
    override fun clear() {
        keyDecryptionErrorDetected = false
        storage.clearAll()
    }

    @Synchronized
    override fun search(query: String, category: MemoryCategory?): List<SemanticMemory> {
        val q = query.trim().lowercase(Locale.US)
        val base = all().filter { it.isUserApproved && (category == null || it.category == category) }
        if (q.isEmpty()) return base
        val terms = tokenize(q)
        return base.mapNotNull { mem ->
            val memTokens = tokenize(mem.text) + tokenize(mem.category.displayName)
            val overlap = memTokens.intersect(terms).size
            val substringHit = mem.text.contains(q, ignoreCase = true)
            if (overlap == 0 && !substringHit) null
            else mem to (overlap * 10 + (if (substringHit) 5 else 0) + mem.importanceScore)
        }.sortedByDescending { it.second }.map { it.first }
    }

    @Synchronized
    override fun relevant(query: String, limit: Int): List<SemanticMemory> {
        val now = clockMs()
        val terms = tokenize(query)
        val approved = all().filter { it.isUserApproved && !it.isExpired(now) }
        if (terms.isEmpty() || approved.isEmpty()) return emptyList()

        val scored = approved.mapNotNull { mem ->
            val textTokens = tokenize(mem.text)
            val catTokens = tokenize(mem.category.displayName)
            val overlap = textTokens.intersect(terms).size
            val catOverlap = catTokens.intersect(terms).size
            if (overlap == 0 && catOverlap == 0) {
                null
            } else {
                val score = overlap * 10 + catOverlap * 4 + mem.importanceScore
                mem to score
            }
        }.sortedWith(compareByDescending<Pair<SemanticMemory, Int>> { it.second }.thenByDescending { it.first.updatedAtEpochMs })
            .take(limit)
            .map { it.first }

        // Update lastAccessedEpochMs cleanly for retrieved memories
        val accessed = scored.map { mem ->
            val updated = mem.copy(lastAccessedEpochMs = now)
            storage.upsertRow(toRow(updated))
            updated
        }
        return accessed
    }

    override fun exportText(): String {
        val items = all()
        if (items.isEmpty()) return ""
        return items.joinToString("\n") { mem ->
            "[${mem.category.displayName}] ${mem.text} (importance ${mem.importanceScore}/5)"
        }
    }

    private fun toRow(memory: SemanticMemory): MemoryRecordRow {
        return MemoryRecordRow(
            id = memory.id,
            encryptedContent = cipher.encrypt(memory.text),
            category = memory.category.name,
            createdAtEpochMs = memory.createdAtEpochMs,
            updatedAtEpochMs = memory.updatedAtEpochMs,
            lastAccessedEpochMs = memory.lastAccessedEpochMs,
            expiresAtEpochMs = memory.expiresAtEpochMs,
            importanceScore = memory.importanceScore,
            isUserApproved = memory.isUserApproved,
            encryptedSourceRef = memory.sourceConversationRef?.let { cipher.encrypt(it) }
        )
    }

    private fun tokenize(text: String): Set<String> {
        return text.lowercase(Locale.US)
            .split(Regex("""\W+"""))
            .filter { it.length > 2 && it !in STOP_WORDS }
            .toSet()
    }

    companion object {
        private val STOP_WORDS = setOf(
            "the", "and", "for", "that", "this", "what", "when", "where", "which", "who",
            "are", "was", "were", "with", "from", "have", "about", "remember", "did", "you", "your"
        )
    }
}

/**
 * Structured SQLite storage backed by Android SQLiteOpenHelper (zero paid dependencies).
 */
class SqliteMemoryRecordStorage(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION),
    MemoryRecordStorage {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_MEMORIES (
                id TEXT PRIMARY KEY,
                encrypted_content TEXT NOT NULL,
                category TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                last_accessed_at INTEGER NOT NULL,
                expires_at INTEGER,
                importance INTEGER NOT NULL,
                is_user_approved INTEGER NOT NULL,
                encrypted_source_ref TEXT
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_mem_category ON $TABLE_MEMORIES(category)")
        db.execSQL("CREATE INDEX idx_mem_updated ON $TABLE_MEMORIES(updated_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_MEMORIES")
        onCreate(db)
    }

    override fun readAllRows(): List<MemoryRecordRow> {
        val db = readableDatabase
        val rows = mutableListOf<MemoryRecordRow>()
        db.query(TABLE_MEMORIES, null, null, null, null, null, "updated_at DESC").use { c ->
            val idIdx = c.getColumnIndexOrThrow("id")
            val contentIdx = c.getColumnIndexOrThrow("encrypted_content")
            val catIdx = c.getColumnIndexOrThrow("category")
            val createdIdx = c.getColumnIndexOrThrow("created_at")
            val updatedIdx = c.getColumnIndexOrThrow("updated_at")
            val accessedIdx = c.getColumnIndexOrThrow("last_accessed_at")
            val expiresIdx = c.getColumnIndexOrThrow("expires_at")
            val impIdx = c.getColumnIndexOrThrow("importance")
            val approvedIdx = c.getColumnIndexOrThrow("is_user_approved")
            val srcIdx = c.getColumnIndexOrThrow("encrypted_source_ref")

            while (c.moveToNext()) {
                rows.add(
                    MemoryRecordRow(
                        id = c.getString(idIdx),
                        encryptedContent = c.getString(contentIdx),
                        category = c.getString(catIdx),
                        createdAtEpochMs = c.getLong(createdIdx),
                        updatedAtEpochMs = c.getLong(updatedIdx),
                        lastAccessedEpochMs = c.getLong(accessedIdx),
                        expiresAtEpochMs = if (c.isNull(expiresIdx)) null else c.getLong(expiresIdx),
                        importanceScore = c.getInt(impIdx),
                        isUserApproved = c.getInt(approvedIdx) == 1,
                        encryptedSourceRef = if (c.isNull(srcIdx)) null else c.getString(srcIdx)
                    )
                )
            }
        }
        return rows
    }

    override fun upsertRow(row: MemoryRecordRow) {
        val cv = ContentValues().apply {
            put("id", row.id)
            put("encrypted_content", row.encryptedContent)
            put("category", row.category)
            put("created_at", row.createdAtEpochMs)
            put("updated_at", row.updatedAtEpochMs)
            put("last_accessed_at", row.lastAccessedEpochMs)
            if (row.expiresAtEpochMs != null) put("expires_at", row.expiresAtEpochMs) else putNull("expires_at")
            put("importance", row.importanceScore)
            put("is_user_approved", if (row.isUserApproved) 1 else 0)
            if (row.encryptedSourceRef != null) put("encrypted_source_ref", row.encryptedSourceRef) else putNull("encrypted_source_ref")
        }
        writableDatabase.insertWithOnConflict(TABLE_MEMORIES, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun deleteRow(id: String) {
        writableDatabase.delete(TABLE_MEMORIES, "id = ?", arrayOf(id))
    }

    override fun clearAll() {
        writableDatabase.delete(TABLE_MEMORIES, null, null)
        runCatching { writableDatabase.execSQL("VACUUM") }
    }

    companion object {
        private const val DB_NAME = "eve_personal_memory.db"
        private const val DB_VERSION = 1
        private const val TABLE_MEMORIES = "memories"
    }
}

/**
 * Legacy-compatible store wrapper that migrates plaintext SharedPreferences semantic items
 * into [EncryptedSemanticMemoryStore] backed by encrypted SQLite + Android Keystore.
 */
class SharedPreferencesSemanticMemoryStore(context: Context) : SemanticMemoryStore {
    private val appCtx = context.applicationContext
    private val legacyPrefs = appCtx.getSharedPreferences("eve_semantic_memory", Context.MODE_PRIVATE)
    private val delegate: EncryptedSemanticMemoryStore by lazy {
        val store = EncryptedSemanticMemoryStore(
            storage = SqliteMemoryRecordStorage(appCtx),
            cipher = AndroidKeystoreMemoryCipher()
        )
        migrateLegacyIfNeeded(store)
        store
    }

    @Synchronized
    private fun migrateLegacyIfNeeded(target: EncryptedSemanticMemoryStore) {
        val raw = legacyPrefs.getString("items", null) ?: return
        if (migrateLegacyJsonToStore(raw, target)) {
            legacyPrefs.edit { remove("items") }
        }
    }

    override fun all(): List<SemanticMemory> = delegate.all()
    override fun save(text: String): SemanticMemory = delegate.save(text)
    override fun saveStructured(
        text: String,
        category: MemoryCategory,
        importanceScore: Int,
        expiresAtEpochMs: Long?,
        sourceConversationRef: String?,
        isUserApproved: Boolean
    ): SemanticMemory = delegate.saveStructured(text, category, importanceScore, expiresAtEpochMs, sourceConversationRef, isUserApproved)

    override fun updateStructured(
        id: String,
        text: String,
        category: MemoryCategory?,
        importanceScore: Int?,
        expiresAtEpochMs: Long?,
        clearExpiration: Boolean
    ): Boolean = delegate.updateStructured(id, text, category, importanceScore, expiresAtEpochMs, clearExpiration)

    override fun delete(id: String) = delegate.delete(id)
    override fun clear() {
        legacyPrefs.edit { clear() }
        delegate.clear()
    }

    override fun search(query: String, category: MemoryCategory?): List<SemanticMemory> = delegate.search(query, category)
    override fun relevant(query: String, limit: Int): List<SemanticMemory> = delegate.relevant(query, limit)
    override fun exportText(): String = delegate.exportText()
    override fun hasKeyError(): Boolean = delegate.hasKeyError()
}

/**
 * Safely migrates legacy plaintext JSON memory items into [target] without duplicates.
 * Returns true only if every non-empty non-sensitive legacy item was encrypted and persisted,
 * so legacy data is never deleted on parse or Keystore failure.
 */
internal fun migrateLegacyJsonToStore(rawJson: String?, target: SemanticMemoryStore): Boolean {
    if (rawJson.isNullOrBlank()) return false
    return runCatching {
        val arr = JSONArray(rawJson)
        val existingTexts = target.all().map { it.text }.toMutableSet()
        for (i in 0 until arr.length()) {
            val text = when (val entry = arr.opt(i)) {
                is org.json.JSONObject -> entry.optString("text", "")
                is String -> entry
                else -> ""
            }.trim()
            if (text.isNotEmpty() && !SensitiveMemoryGuard.isSensitive(text) && existingTexts.add(text)) {
                target.saveStructured(
                    text = text,
                    sourceConversationRef = "legacy_migration",
                    isUserApproved = true
                )
            }
        }
        true
    }.getOrDefault(false)
}

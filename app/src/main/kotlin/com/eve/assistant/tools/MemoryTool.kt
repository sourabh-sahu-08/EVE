package com.eve.assistant.tools

import com.eve.assistant.data.local.MemoryCategory
import com.eve.assistant.data.local.SemanticMemoryStore
import com.eve.assistant.data.local.SensitiveMemoryGuard

/**
 * Privacy-first personal memory tool enforcing explicit user confirmation for
 * saving, updating, and deleting memories, and pure local retrieval for search/listing.
 */
class MemoryTool(private val store: SemanticMemoryStore) {

    fun prepareSaveMemory(content: String, sourceRef: String? = null): PendingToolAction {
        val clean = content.trim()
        if (clean.isEmpty()) {
            return PendingToolAction(
                toolId = "save_memory",
                confirmationPrompt = "What preference or fact would you like me to remember?",
                execute = { ToolResult(true, "save_memory", "Nothing to save because no memory content was provided.") }
            )
        }
        if (SensitiveMemoryGuard.isSensitive(clean)) {
            return PendingToolAction(
                toolId = "save_memory",
                confirmationPrompt = "For your security, I cannot store passwords, API keys, tokens, or financial account details in personal memory.",
                execute = {
                    ToolResult(
                        handled = false,
                        toolId = "save_memory",
                        spokenResponse = "Refused to store sensitive credentials or financial information."
                    )
                }
            )
        }

        val inferredCategory = MemoryCategory.inferFromText(clean)
        return PendingToolAction(
            toolId = "save_memory",
            confirmationPrompt = "Should I save under ${inferredCategory.displayName}: \"$clean\"? Say yes to confirm or no to cancel.",
            execute = {
                runCatching {
                    store.saveStructured(
                        text = clean,
                        category = inferredCategory,
                        sourceConversationRef = sourceRef
                    )
                    ToolResult(
                        handled = true,
                        toolId = "save_memory",
                        spokenResponse = "Got it. I'll remember that: $clean."
                    )
                }.getOrElse {
                    ToolResult(
                        handled = true,
                        toolId = "save_memory",
                        spokenResponse = "I couldn't save that memory safely: ${it.localizedMessage ?: "storage error"}"
                    )
                }
            }
        )
    }

    fun prepareUpdateMemory(targetQuery: String, newContent: String): PendingToolAction {
        val cleanNew = newContent.trim()
        if (SensitiveMemoryGuard.isSensitive(cleanNew)) {
            return PendingToolAction(
                toolId = "update_memory",
                confirmationPrompt = "I cannot store passwords, API keys, tokens, or financial details in memory.",
                execute = { ToolResult(true, "update_memory", "Refused to store sensitive information.") }
            )
        }

        val matches = store.search(targetQuery)
        if (matches.isEmpty()) {
            return PendingToolAction(
                toolId = "update_memory",
                confirmationPrompt = "I couldn't find an existing saved memory matching \"$targetQuery\" to update.",
                execute = {
                    ToolResult(true, "update_memory", "No saved memory matched \"$targetQuery\".")
                }
            )
        }

        val target = matches.first()
        return PendingToolAction(
            toolId = "update_memory",
            confirmationPrompt = "Should I update your memory \"${target.text}\" to \"$cleanNew\"? Say yes to confirm.",
            execute = {
                val updated = store.updateStructured(id = target.id, text = cleanNew)
                ToolResult(
                    handled = true,
                    toolId = "update_memory",
                    spokenResponse = if (updated) {
                        "Updated your memory to: $cleanNew."
                    } else {
                        "That memory could not be updated because it no longer exists."
                    }
                )
            }
        )
    }

    fun prepareDeleteMemory(targetQuery: String): PendingToolAction {
        val matches = store.search(targetQuery)
        if (matches.isEmpty()) {
            return PendingToolAction(
                toolId = "delete_memory",
                confirmationPrompt = "I couldn't find any saved memory matching \"$targetQuery\" to forget.",
                execute = {
                    ToolResult(true, "delete_memory", "No saved memory matched \"$targetQuery\".")
                }
            )
        }

        val target = matches.first()
        val extraNote = if (matches.size > 1) " (${matches.size} matches found; starting with the closest match)" else ""
        return PendingToolAction(
            toolId = "delete_memory",
            confirmationPrompt = "Should I permanently forget this memory$extraNote: \"${target.text}\"? Say yes to delete or no to cancel.",
            execute = {
                store.delete(target.id)
                ToolResult(
                    handled = true,
                    toolId = "delete_memory",
                    spokenResponse = "Done. I have forgotten \"${target.text}\"."
                )
            }
        )
    }

    fun searchMemory(query: String): ToolResult {
        if (store.hasKeyError()) {
            return ToolResult(
                handled = true,
                toolId = "search_memory",
                spokenResponse = "Your personal memory encryption key could not be accessed cleanly. Please review Memory Management."
            )
        }
        val matches = store.relevant(query, limit = 4)
            .ifEmpty { store.search(query).take(4) }

        if (matches.isEmpty()) {
            return ToolResult(
                handled = true,
                toolId = "search_memory",
                spokenResponse = "I don't have any saved personal memories matching that yet."
            )
        }

        val summary = matches.joinToString(". ") { "[${it.category.displayName}] ${it.text}" }
        return ToolResult(
            handled = true,
            toolId = "search_memory",
            spokenResponse = "Here is what you asked me to remember: $summary."
        )
    }

    fun listMemories(): ToolResult {
        val all = store.all()
        if (all.isEmpty()) {
            return ToolResult(
                handled = true,
                toolId = "list_memories",
                spokenResponse = "You have no saved personal memories yet."
            )
        }
        val preview = all.take(5).joinToString(". ") { "${it.category.displayName}: ${it.text}" }
        val extra = if (all.size > 5) " Plus ${all.size - 5} more in Memory Management." else ""
        return ToolResult(
            handled = true,
            toolId = "list_memories",
            spokenResponse = "You have ${all.size} saved ${if (all.size == 1) "memory" else "memories"}. $preview.$extra"
        )
    }
}

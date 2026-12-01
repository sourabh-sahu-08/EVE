package com.eve.assistant.tools

/**
 * Short-term conversational entity tracker for resolving pronouns and follow-up
 * references across consecutive voice turns (e.g., "Who is Rahul?" -> "Call him").
 */
class ConversationContextTracker {

    var lastContactName: String? = null
        private set
    var lastPhoneNumber: String? = null
        private set

    fun resolveFollowUp(rawQuery: String): String {
        val trimmed = rawQuery.trim()
        val normalized = trimmed.lowercase().replace(Regex("""[?!.,]+$"""), "").trim()

        val callPronounMatch = Regex(
            """^(?:hey eve,?\s+|eve,?\s+)?(?:call|dial|phone)\s+(him|her|them|that person|that contact)$""",
            RegexOption.IGNORE_CASE
        ).matchEntire(normalized)
        if (callPronounMatch != null) {
            lastContactName?.let { name -> return "call $name" }
            lastPhoneNumber?.let { num -> return "call $num" }
        }

        val numberPronounMatch = Regex(
            """^(?:hey eve,?\s+|eve,?\s+)?(?:call|dial|phone)\s+(?:that number|this number|it)$""",
            RegexOption.IGNORE_CASE
        ).matchEntire(normalized)
        if (numberPronounMatch != null) {
            lastPhoneNumber?.let { num -> return "call $num" }
        }

        return trimmed
    }

    fun observeQuery(intent: ToolIntent, result: ToolResult?) {
        when (intent) {
            is ToolIntent.SearchContact -> {
                lastContactName = intent.query
                result?.spokenResponse?.let { extractNumber(it)?.let { num -> lastPhoneNumber = num } }
            }
            is ToolIntent.CallContact -> {
                lastContactName = intent.contactName
            }
            is ToolIntent.CallNumber -> {
                lastPhoneNumber = intent.phoneNumber
            }
            else -> Unit
        }
    }

    fun observeContactSearchQuery(rawQuery: String) {
        val match = Regex(
            """^(?:who is|find|search for)\s+([a-zA-Z][a-zA-Z\s]{1,30})$""",
            RegexOption.IGNORE_CASE
        ).matchEntire(rawQuery.trim().replace(Regex("""[?!.,]+$"""), ""))
        if (match != null) {
            val candidate = match.groupValues[1].trim()
            if (candidate.lowercase() !in setOf("this", "that", "there", "here", "she", "he", "eve")) {
                lastContactName = candidate
            }
        }
    }

    fun clear() {
        lastContactName = null
        lastPhoneNumber = null
    }

    private fun extractNumber(text: String): String? {
        return Regex("""\+?\d[\d\-\s]{5,18}\d""").find(text)?.value
            ?.replace(Regex("""[\s-]"""), "")
    }
}

package com.eve.assistant.tools

/**
 * Context-aware short-term entity & action tracker for resolving pronouns,
 * ordinals ("second one"), repetition ("do that"), and value adjustments ("change it to 7").
 */
class ConversationContextTracker {

    var lastContactName: String? = null
        private set
    var lastPhoneNumber: String? = null
        private set
    var lastCandidateNames: List<String> = emptyList()
        private set
    var lastAppName: String? = null
        private set
    var lastVolumeStream: VolumeStream? = null
        private set
    var lastAlarmHour24: Int? = null
        private set
    var lastAlarmMinute: Int? = null
        private set
    var lastResolvedCommand: String? = null
        private set
    var lastIntentType: String? = null
        private set

    fun resolveFollowUp(rawQuery: String): String {
        val trimmed = rawQuery.trim()
        val normalized = trimmed.lowercase()
            .replace(Regex("""^(?:hey eve,?\s+|eve,?\s+|please\s+)"""), "")
            .replace(Regex("""[?!.,।]+$"""), "")
            .trim()

        // 1. "do that" / "repeat that" / "phir se karo"
        if (normalized in setOf("do that", "do that again", "repeat that", "same again", "phir se karo", "wahi karo")) {
            lastResolvedCommand?.let { return it }
        }

        // 2. Ordinal references: "open the second one", "call the first one", "dusre wale ko call karo"
        extractOrdinalIndex(normalized)?.let { idx ->
            val candidate = lastCandidateNames.getOrNull(idx)
            if (candidate != null) {
                return when {
                    normalized.contains("message") || normalized.contains("text") || normalized.contains("sms") ->
                        "message $candidate"
                    normalized.contains("call") || normalized.contains("dial") || normalized.contains("phone") ->
                        "call $candidate"
                    normalized.contains("open") || normalized.contains("launch") ->
                        "open $candidate"
                    else -> "call $candidate"
                }
            }
        }

        // 3. Call pronoun follow-ups ("call him", "usko call karo")
        val callPronounMatch = Regex(
            """^(?:(?:call|dial|phone)\s+(him|her|them|that person|that contact|that number|this number|it)|(?:usko|usse|unhe)\s+(?:call|phone)\s+(?:karo|lagao))$""",
            RegexOption.IGNORE_CASE
        ).matchEntire(normalized)
        if (callPronounMatch != null) {
            if (normalized.contains("number") || normalized.endsWith(" it")) {
                lastPhoneNumber?.let { num -> return "call $num" }
            }
            lastContactName?.let { name -> return "call $name" }
            lastPhoneNumber?.let { num -> return "call $num" }
        }

        // 4. SMS pronoun follow-ups ("message him", "text her", "usse message bhejo")
        Regex(
            """^(?:(?:message|text|sms)\s+(?:to\s+)?(him|her|them|that person|that contact)|(?:usko|usse)\s+(?:message|sms)\s+(?:bhejo|karo))$""",
            RegexOption.IGNORE_CASE
        ).matchEntire(normalized)?.let {
            lastContactName?.let { name -> return "message $name" }
        }

        // 5. Contextual numeric adjustments ("change it to 7", "set it to 70 percent", "make it 8 pm")
        Regex(
            """^(?:change|set|make|update)\s+(?:it|that|the time|alarm|volume)\s+(?:to\s+)?(\d{1,3})(?:[:.](\d{2}))?\s*(%|percent|a\.?m\.?|p\.?m\.?|baje)?$""",
            RegexOption.IGNORE_CASE
        ).matchEntire(normalized)?.let { m ->
            val primaryNum = m.groupValues[1].toIntOrNull()
            val minuteNum = m.groupValues[2].toIntOrNull() ?: 0
            val suffix = m.groupValues[3].replace(".", "").lowercase()
            if (primaryNum != null) {
                when {
                    suffix == "%" || suffix == "percent" || lastIntentType == "volume" -> {
                        val streamName = (lastVolumeStream ?: VolumeStream.MEDIA).name.lowercase()
                        return "set $streamName volume to ${primaryNum.coerceIn(0, 100)} percent"
                    }
                    lastIntentType == "alarm" || suffix in setOf("am", "pm", "baje") || primaryNum in 1..23 -> {
                        val amPmSuffix = if (suffix in setOf("am", "pm")) " $suffix" else ""
                        val minStr = minuteNum.toString().padStart(2, '0')
                        return "set an alarm for $primaryNum:$minStr$amPmSuffix"
                    }
                }
            }
        }

        // 6. "open it" / "launch it"
        if (normalized in setOf("open it", "launch it") && !lastAppName.isNullOrBlank()) {
            return "open $lastAppName"
        }

        return trimmed
    }

    fun observeCandidates(names: List<String>) {
        if (names.isNotEmpty()) {
            lastCandidateNames = names.take(5)
        }
    }

    fun observeQuery(intent: ToolIntent, result: ToolResult?) {
        when (intent) {
            is ToolIntent.CallContact -> {
                lastContactName = intent.contactName
                lastIntentType = "call"
                lastResolvedCommand = "call ${intent.contactName}"
                result?.spokenResponse?.let(::extractCommaCandidatesFromPrompt)
            }
            is ToolIntent.SearchContact -> {
                lastContactName = intent.query
                result?.spokenResponse?.let {
                    extractNumber(it)?.let { num -> lastPhoneNumber = num }
                    extractCommaCandidatesFromPrompt(it)
                }
            }
            is ToolIntent.CallNumber -> {
                lastPhoneNumber = intent.phoneNumber
                lastIntentType = "call"
                lastResolvedCommand = "call ${intent.phoneNumber}"
            }
            is ToolIntent.PrepareSms -> {
                lastContactName = intent.contactNameOrQuery()
                lastIntentType = "sms"
                lastResolvedCommand = if (intent.messageBody.isBlank()) {
                    "message ${intent.contactQuery}"
                } else {
                    "send ${intent.contactQuery} a message saying ${intent.messageBody}"
                }
            }
            is ToolIntent.OpenApp -> {
                lastAppName = intent.appName
                lastIntentType = "app"
                lastResolvedCommand = "open ${intent.appName}"
            }
            is ToolIntent.SetVolumePercent -> {
                lastVolumeStream = intent.stream
                lastIntentType = "volume"
                lastResolvedCommand = "set ${intent.stream.name.lowercase()} volume to ${intent.percent} percent"
            }
            is ToolIntent.ReadVolume -> {
                lastVolumeStream = intent.stream
                lastIntentType = "volume"
            }
            is ToolIntent.SetAlarm -> {
                lastAlarmHour24 = intent.hour24
                lastAlarmMinute = intent.minute
                lastIntentType = "alarm"
                lastResolvedCommand = "set an alarm for ${intent.hour24}:${intent.minute.toString().padStart(2, '0')}"
            }
            is ToolIntent.SetFlashlight -> {
                lastIntentType = "flashlight"
                lastResolvedCommand = if (intent.enabled) "turn on flashlight" else "turn off flashlight"
            }
            else -> Unit
        }
    }

    fun observeContactSearchQuery(rawQuery: String) {
        val cleaned = rawQuery.trim().replace(Regex("""[?!.,]+$"""), "")
        val match = Regex(
            """^(?:who is|find|search for|about)\s+([a-zA-Z][a-zA-Z\s]{1,30})$""",
            RegexOption.IGNORE_CASE
        ).matchEntire(cleaned)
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
        lastCandidateNames = emptyList()
        lastAppName = null
        lastVolumeStream = null
        lastAlarmHour24 = null
        lastAlarmMinute = null
        lastResolvedCommand = null
        lastIntentType = null
    }

    private fun ToolIntent.PrepareSms.contactNameOrQuery(): String = contactQuery

    private fun extractCommaCandidatesFromPrompt(response: String) {
        val m = Regex("""matching\s+.+?:\s+([^.]+)\.""", RegexOption.IGNORE_CASE).find(response) ?: return
        val names = m.groupValues[1].split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (names.isNotEmpty()) {
            lastCandidateNames = names.take(5)
        }
    }

    private fun extractNumber(text: String): String? {
        return Regex("""\+?\d[\d\-\s]{5,18}\d""").find(text)?.value
            ?.replace(Regex("""[\s-]"""), "")
    }

    private fun extractOrdinalIndex(normalized: String): Int? = when {
        Regex("""\b(first|1st|pehla|pehle)\b""").containsMatchIn(normalized) -> 0
        Regex("""\b(second|2nd|dusra|dusre)\b""").containsMatchIn(normalized) -> 1
        Regex("""\b(third|3rd|tisra|tisre)\b""").containsMatchIn(normalized) -> 2
        Regex("""\b(fourth|4th|chautha|chauthe)\b""").containsMatchIn(normalized) -> 3
        Regex("""\b(fifth|5th|panchva|panchve)\b""").containsMatchIn(normalized) -> 4
        else -> null
    }
}

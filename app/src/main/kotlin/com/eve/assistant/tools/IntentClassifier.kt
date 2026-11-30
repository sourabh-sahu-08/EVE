package com.eve.assistant.tools

/**
 * Lightweight, zero-cost deterministic intent classifier.
 * Routes device info, device action, and productivity commands to local tools while
 * passing general knowledge / conversational prompts straight to the Phase 3 AI backend.
 */
class IntentClassifier {

    companion object {
        private val CONFIRM_PHRASES = setOf(
            "yes", "yeah", "yep", "yup", "sure", "ok", "okay", "confirm",
            "go ahead", "do it", "please do", "open it", "proceed", "affirmative"
        )
        private val CANCEL_PHRASES = setOf(
            "no", "nope", "nah", "cancel", "stop", "never mind", "nevermind",
            "don't", "dont", "abort", "cancel that"
        )

        private val NON_APP_NOUNS = setOf(
            "a", "an", "the", "up", "it", "source", "ended", "mind", "eyes", "door", "window"
        )

        private val ALARM_REGEX = Regex(
            """(?:set\s+(?:an\s+)?alarm\s+(?:for\s+|at\s+)?|wake\s+me\s+(?:up\s+)?at\s+|alarm\s+(?:for\s+|at\s+)?)(\d{1,2})(?:[:.\s](\d{2}))?\s*(a\.?m\.?|p\.?m\.?)?""",
            RegexOption.IGNORE_CASE
        )

        private val NOTE_PREFIXES = listOf(
            "remember to ",
            "remind me to ",
            "add a note to ",
            "add a note ",
            "add note ",
            "take a note ",
            "save a note ",
            "note that ",
            "create a reminder to ",
            "create a reminder "
        )

        private val DOMAIN_REGEX = Regex(
            """(?:https?://)?([a-z0-9-]+(?:\.[a-z0-9-]+)+(?:/[^\s]*)?)""",
            RegexOption.IGNORE_CASE
        )
    }

    fun classify(rawInput: String, hasPendingConfirmation: Boolean = false): ToolIntent {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return ToolIntent.GeneralChat

        val normalized = trimmed.lowercase()
            .replace(Regex("""[?!.,]+$"""), "")
            .trim()

        // 1. Confirmation follow-ups take priority when an action awaits confirmation
        if (hasPendingConfirmation) {
            if (normalized in CONFIRM_PHRASES) return ToolIntent.ConfirmPendingAction
            if (normalized in CANCEL_PHRASES) return ToolIntent.CancelPendingAction
        }

        val stripped = normalized
            .removePrefix("hey eve, ")
            .removePrefix("hey eve ")
            .removePrefix("eve, ")
            .removePrefix("eve ")
            .trim()

        // Call Management & In-Call Audio Controls
        if (stripped in setOf("answer call", "answer the call", "answer phone", "pick up", "pick up the phone", "accept call")) {
            return ToolIntent.AnswerIncomingCall
        }
        if (stripped in setOf("reject call", "decline call", "reject phone", "dismiss call", "decline the call")) {
            return ToolIntent.RejectIncomingCall
        }
        if (stripped in setOf("hang up", "end call", "disconnect call", "cut the call", "terminate call", "end the call")) {
            return ToolIntent.EndActiveCall
        }
        if (stripped in setOf("mute call", "mute microphone", "mute mic", "mute audio")) {
            return ToolIntent.MuteActiveCall(true)
        }
        if (stripped in setOf("unmute call", "unmute microphone", "unmute mic", "unmute audio")) {
            return ToolIntent.MuteActiveCall(false)
        }
        if (stripped in setOf("turn on speaker", "speaker on", "switch to speaker", "enable speaker")) {
            return ToolIntent.ToggleSpeaker(true)
        }
        if (stripped in setOf("turn off speaker", "speaker off", "disable speaker", "switch to earpiece")) {
            return ToolIntent.ToggleSpeaker(false)
        }

        // Redial
        if (stripped in setOf("redial", "redial last number", "redial the last number", "call back", "call the last number", "call last number")) {
            return ToolIntent.RedialLastCall
        }

        // Contact Search
        val searchPrefixes = listOf("search contact ", "find contact ", "look up contact ", "lookup contact ")
        for (prefix in searchPrefixes) {
            if (stripped.startsWith(prefix)) {
                val query = stripped.substring(prefix.length).trim()
                if (query.isNotEmpty()) return ToolIntent.SearchContact(query)
            }
        }

        // Outgoing Calls ("call Rahul", "call 9876543210", "call my mother")
        val callPrefixes = listOf("call ", "dial ", "phone ")
        for (prefix in callPrefixes) {
            if (stripped.startsWith(prefix)) {
                val rawTarget = stripped.substring(prefix.length).trim()
                val target = rawTarget.removePrefix("to ").trim()
                if (target.isNotEmpty()) {
                    val phoneDigitsClean = target.replace(Regex("""[\s\-()]"""), "")
                    val isPureNumber = phoneDigitsClean.isNotEmpty() && phoneDigitsClean.all { it.isDigit() || it == '+' }
                    if (isPureNumber && phoneDigitsClean.filter { it.isDigit() }.length >= 3) {
                        return ToolIntent.CallNumber(phoneDigitsClean)
                    } else if (target !in setOf("back", "off", "it", "me", "notes", "reminders")) {
                        return ToolIntent.CallContact(target)
                    }
                }
            }
        }

        // 2. Productivity notes & reminders
        if (normalized in setOf("cancel my next reminder", "cancel my next reminder", "cancel the next reminder")) return ToolIntent.CancelNextReminder
        val move = Regex("^reschedule my next reminder in (\\d+) (minute|minutes|hour|hours)$").matchEntire(normalized)
        if (move != null) {
            val n = move.groupValues[1].toIntOrNull()
            if (n != null && n in 1..10080) return ToolIntent.RescheduleNextReminder(System.currentTimeMillis() + n * if (move.groupValues[2].startsWith("hour")) 3_600_000L else 60_000L)
        }
        val absolute = Regex("^remind me to (.+) on (\\d{4}-\\d{2}-\\d{2}) at (\\d{1,2}:\\d{2})$").matchEntire(normalized)
        if (absolute != null) {
            val date = runCatching { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).apply { isLenient = false }.parse("${absolute.groupValues[2]} ${absolute.groupValues[3]}")?.time }.getOrNull()
            if (date != null && date > System.currentTimeMillis()) return ToolIntent.ScheduleReminder(absolute.groupValues[1], date)
        }
        val relative = Regex("^(?:remind me to|set a reminder to) (.+) in (\\d+) (minute|minutes|hour|hours)$", RegexOption.IGNORE_CASE).matchEntire(normalized)
        if (relative != null) {
            val amount = relative.groupValues[2].toIntOrNull()
            if (amount != null && amount in 1..10080) {
                val multiplier = if (relative.groupValues[3].startsWith("hour")) 3_600_000L else 60_000L
                return ToolIntent.ScheduleReminder(relative.groupValues[1], System.currentTimeMillis() + amount * multiplier)
            }
        }
        for (prefix in NOTE_PREFIXES) {
            if (normalized.startsWith(prefix)) {
                val content = trimmed.substring(prefix.length).trim()
                if (content.isNotEmpty()) return ToolIntent.SaveNote(content)
            }
        }
        if (normalized in setOf(
                "what are my notes", "read my notes", "list my notes", "list notes",
                "show my notes", "show notes", "what are my reminders", "read my reminders",
                "list reminders", "my notes", "my reminders"
            )
        ) {
            return ToolIntent.ListNotes
        }
        if (normalized in setOf(
                "clear notes", "clear my notes", "delete all notes",
                "clear reminders", "clear my reminders", "delete all reminders"
            )
        ) {
            return ToolIntent.ClearNotes
        }

        // 3. Alarm scheduling
        ALARM_REGEX.find(normalized)?.let { match ->
            val rawHour = match.groupValues[1].toIntOrNull()
            val minute = match.groupValues[2].toIntOrNull() ?: 0
            val amPm = match.groupValues[3].replace(".", "").lowercase()
            if (rawHour != null && rawHour in 0..23 && minute in 0..59) {
                val hour24 = when {
                    amPm == "pm" && rawHour in 1..11 -> rawHour + 12
                    amPm == "am" && rawHour == 12 -> 0
                    else -> rawHour
                }
                if (hour24 in 0..23) {
                    return ToolIntent.SetAlarm(hour24 = hour24, minute = minute)
                }
            }
        }

        // 4. Settings shortcuts
        if (normalized.contains("setting")) {
            return when {
                normalized.contains("wi-fi") || normalized.contains("wifi") ->
                    ToolIntent.OpenSettings(SettingsTarget.WIFI)
                normalized.contains("bluetooth") ->
                    ToolIntent.OpenSettings(SettingsTarget.BLUETOOTH)
                normalized.contains("battery") ->
                    ToolIntent.OpenSettings(SettingsTarget.BATTERY)
                normalized.contains("app settings") || normalized.contains("app info") ->
                    ToolIntent.OpenSettings(SettingsTarget.APP_DETAILS)
                normalized.startsWith("open ") || normalized.startsWith("go to ") || normalized.startsWith("show ") ->
                    ToolIntent.OpenSettings(SettingsTarget.MAIN)
                else -> ToolIntent.GeneralChat
            }
        }

        // 5. Read-only device info tools
        if (isTimeOrDateQuery(normalized)) return ToolIntent.GetTimeDate
        if (isBatteryQuery(normalized)) return ToolIntent.GetBatteryStatus
        if (isConnectivityQuery(normalized)) return ToolIntent.GetConnectivityStatus
        if (isDeviceInfoQuery(normalized)) return ToolIntent.GetDeviceInfo

        // 6. Share text action
        if (normalized.startsWith("share this ") || normalized.startsWith("share message ")) {
            val content = trimmed.substringAfter(' ').substringAfter(' ').trim()
            if (content.isNotEmpty()) return ToolIntent.ShareText(content)
        }

        // 7. Website or app launch
        if (normalized.startsWith("open ") || normalized.startsWith("launch ") || normalized.startsWith("go to website ")) {
            val targetRaw = when {
                normalized.startsWith("open website ") -> trimmed.substring(13).trim()
                normalized.startsWith("go to website ") -> trimmed.substring(14).trim()
                normalized.startsWith("open ") -> trimmed.substring(5).trim()
                else -> trimmed.substring(7).trim()
            }
            val cleanTarget = targetRaw.replace(Regex("""[?!.,]+$"""), "").trim()
            if (cleanTarget.isNotEmpty()) {
                val domainMatch = DOMAIN_REGEX.matchEntire(cleanTarget)
                if (domainMatch != null) {
                    val hostOrPath = domainMatch.groupValues[1]
                    val fullUrl = if (cleanTarget.startsWith("http://", true) || cleanTarget.startsWith("https://", true)) {
                        cleanTarget
                    } else {
                        "https://$hostOrPath"
                    }
                    return ToolIntent.OpenWebsite(url = fullUrl, displayName = hostOrPath)
                }

                val firstWord = cleanTarget.lowercase().split(' ').firstOrNull() ?: ""
                val wordCount = cleanTarget.split(Regex("""\s+""")).size
                if (wordCount <= 4 && firstWord !in NON_APP_NOUNS) {
                    return ToolIntent.OpenApp(cleanTarget)
                }
            }
        }

        return ToolIntent.GeneralChat
    }

    private fun isTimeOrDateQuery(q: String): Boolean {
        val phrases = listOf(
            "what time is it", "what's the time", "whats the time", "tell me the time",
            "current time", "time now", "what date is it", "what is the date",
            "what's today's date", "whats todays date", "what is today's date",
            "what day is today", "today's date", "todays date"
        )
        return phrases.any { q == it || q.startsWith("$it ") }
    }

    private fun isBatteryQuery(q: String): Boolean {
        if (q.contains("how do") || q.contains("why does") || q.contains("explain")) return false
        val triggers = listOf(
            "battery level", "battery status", "battery percentage",
            "my battery", "check battery", "how much battery",
            "is my phone charging", "is it charging"
        )
        return q == "battery" || triggers.any { q.contains(it) }
    }

    private fun isConnectivityQuery(q: String): Boolean {
        val triggers = listOf(
            "am i online", "am i connected", "check internet", "internet status",
            "wifi status", "wi-fi status", "network status", "is wifi connected",
            "check connection", "connection status"
        )
        return triggers.any { q.contains(it) }
    }

    private fun isDeviceInfoQuery(q: String): Boolean {
        val triggers = listOf(
            "device info", "device information", "what phone is this",
            "phone model", "android version", "system info"
        )
        return triggers.any { q.contains(it) }
    }
}

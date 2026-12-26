package com.eve.assistant.tools

/**
 * Lightweight, zero-cost deterministic intent classifier.
 * Routes device info, device action, reminder/note, memory, and call commands to local tools while
 * passing general knowledge / conversational prompts straight to the multi-provider AI backend.
 * Supports primary English phrasing and common Hindi voice commands.
 */
class IntentClassifier {

    companion object {
        private val CONFIRM_PHRASES = setOf(
            "yes", "yeah", "yep", "yup", "sure", "ok", "okay", "confirm",
            "go ahead", "do it", "please do", "open it", "proceed", "affirmative",
            "haan", "han", "theek hai", "kar do", "हां", "ठीक है", "कर दो"
        )
        private val CANCEL_PHRASES = setOf(
            "no", "nope", "nah", "cancel", "stop", "never mind", "nevermind",
            "don't", "dont", "abort", "cancel that",
            "nahi", "mat karo", "नहीं", "रद्द करो"
        )

        private val NON_APP_NOUNS = setOf(
            "a", "an", "the", "up", "it", "source", "ended", "mind", "eyes", "door", "window"
        )

        private val ALARM_REGEX = Regex(
            """(?:set\s+(?:an\s+)?alarm\s+(?:for\s+|at\s+)?|wake\s+me\s+(?:up\s+)?at\s+|alarm\s+(?:for\s+|at\s+)?)(\d{1,2})(?:[:.\s](\d{2}))?\s*(a\.?m\.?|p\.?m\.?)?""",
            RegexOption.IGNORE_CASE
        )

        private val MEMORY_PREFIXES = listOf(
            "remember that ",
            "save to memory that ",
            "remember my preference ",
            "remember preference ",
            "yaad rakhna ki ",
            "yaad rakho ki ",
            "याद रखो कि ",
            "याद रखना कि "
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

        private val HINDI_CALL_CONTACT_REGEX = Regex(
            """^(.+?)\s+ko\s+(?:call|phone)\s+(?:karo|lagao)$""",
            RegexOption.IGNORE_CASE
        )

        private val HINDI_SMS_CONTACT_REGEX = Regex(
            """^(.+?)\s+ko\s+(?:message|sms|text)\s+(?:bhejo|karo|likho)$""",
            RegexOption.IGNORE_CASE
        )

        private val HINDI_ALARM_REGEX = Regex(
            """^(?:kal\s+|subah\s+|shaam\s+|raat\s+)*(\d{1,2})(?:[:.](\d{2}))?\s*baje\s+(?:ka\s+)?alarm\s+(?:laga\s*do|set\s*karo|lagao)$""",
            RegexOption.IGNORE_CASE
        )

        private val POLITE_FILLER_PREFIXES = listOf(
            "can you please ", "could you please ", "would you please ",
            "can you ", "could you ", "would you ", "please ", "kindly ",
            "zara ", "ek kaam karo "
        )
    }

    fun classifyWithConfidence(
        rawInput: String,
        hasPendingConfirmation: Boolean = false
    ): IntentClassificationResult {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return IntentClassificationResult(
                intent = ToolIntent.GeneralChat,
                confidence = 0.0f,
                clarificationQuestion = "I didn't catch that. How can I help you?"
            )
        }

        val normalized = trimmed.lowercase()
            .replace(Regex("""[?!.,।]+$"""), "")
            .trim()

        if (hasPendingConfirmation) {
            if (normalized in CONFIRM_PHRASES) {
                return IntentClassificationResult(ToolIntent.ConfirmPendingAction, 0.98f)
            }
            if (normalized in CANCEL_PHRASES) {
                return IntentClassificationResult(ToolIntent.CancelPendingAction, 0.98f)
            }
        }

        val strippedOriginalInitial = stripWakePrefixPreservingCase(trimmed)
        val strippedOriginal = stripPoliteFillerPreservingCase(strippedOriginalInitial)
        val stripped = strippedOriginal.lowercase()
            .replace(Regex("""[?!.,।]+$"""), "")
            .trim()

        // Ambiguous / underspecified utterances -> explicit clarification (low confidence)
        ambiguityCheck(stripped)?.let { return it }

        val resolved = classifyCore(strippedOriginal, stripped)
        val confidence = if (resolved is ToolIntent.GeneralChat) 0.55f else 0.94f
        return IntentClassificationResult(intent = resolved, confidence = confidence)
    }

    fun classify(rawInput: String, hasPendingConfirmation: Boolean = false): ToolIntent {
        return classifyWithConfidence(rawInput, hasPendingConfirmation).intent
    }

    private fun ambiguityCheck(stripped: String): IntentClassificationResult? {
        return when (stripped) {
            "call", "dial", "phone", "call someone" -> IntentClassificationResult(
                intent = ToolIntent.GeneralChat,
                confidence = 0.42f,
                clarificationQuestion = "Who would you like me to call?"
            )
            "message", "sms", "text", "send message", "send a message" -> IntentClassificationResult(
                intent = ToolIntent.GeneralChat,
                confidence = 0.42f,
                clarificationQuestion = "Who should I prepare the message for?"
            )
            "open", "launch" -> IntentClassificationResult(
                intent = ToolIntent.GeneralChat,
                confidence = 0.42f,
                clarificationQuestion = "Which app, website, or settings panel would you like me to open?"
            )
            "remind me", "set a reminder", "create a reminder" -> IntentClassificationResult(
                intent = ToolIntent.GeneralChat,
                confidence = 0.45f,
                clarificationQuestion = "What would you like me to remind you about, and at what time?"
            )
            "do that", "do that again", "repeat that", "phir se karo",
            "call him", "call her", "call them", "message him", "text her",
            "open it", "open the second one", "call the second one", "call the first one" -> IntentClassificationResult(
                intent = ToolIntent.GeneralChat,
                confidence = 0.35f,
                clarificationQuestion = "I don't have an active previous item in this session to refer to. Could you name the contact, app, or action explicitly?"
            )
            else -> if (Regex("""^(?:change|set|make|update)\s+(?:it|that)\s+to\s+.+$""").matches(stripped)) {
                IntentClassificationResult(
                    intent = ToolIntent.GeneralChat,
                    confidence = 0.35f,
                    clarificationQuestion = "Could you tell me whether you want to adjust an alarm, reminder, or volume setting?"
                )
            } else {
                null
            }
        }
    }

    private fun classifyCore(strippedOriginal: String, stripped: String): ToolIntent {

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

        // Call History Intelligence (local READ_CALL_LOG)
        if (stripped in setOf("who called me yesterday", "did anyone call me yesterday", "calls from yesterday", "yesterday's calls", "yesterdays calls")) {
            return ToolIntent.QueryCallsYesterday
        }
        if (stripped in setOf("how many missed calls do i have", "how many missed calls", "missed call count", "count my missed calls")) {
            return ToolIntent.QueryMissedCalls(countOnly = true)
        }
        if (stripped in setOf("show missed calls", "show my missed calls", "what are my missed calls", "any missed calls", "missed calls", "list missed calls")) {
            return ToolIntent.QueryMissedCalls(countOnly = false)
        }
        if (stripped in setOf("who called me last", "who was my last caller", "who called last", "last caller")) {
            return ToolIntent.QueryLastCaller
        }
        if (stripped in setOf("show recent outgoing calls", "recent outgoing calls", "show outgoing calls", "who did i call recently")) {
            return ToolIntent.QueryRecentOutgoingCalls
        }
        Regex("""^when did (.+?) (?:last )?call(?: me)?$""", RegexOption.IGNORE_CASE).matchEntire(stripped)?.let { m ->
            val contact = m.groupValues[1].trim()
            if (contact.isNotEmpty()) return ToolIntent.QueryContactLastCall(contact)
        }

        // Contact Search
        val searchPrefixes = listOf("search contact ", "find contact ", "look up contact ", "lookup contact ")
        for (prefix in searchPrefixes) {
            if (stripped.startsWith(prefix)) {
                val query = stripped.substring(prefix.length).trim()
                if (query.isNotEmpty()) return ToolIntent.SearchContact(query)
            }
        }

        // Hindi Outgoing Call phrasing ("Rahul ko call karo")
        HINDI_CALL_CONTACT_REGEX.matchEntire(stripped)?.let { m ->
            val target = m.groupValues[1].trim()
            if (target.isNotEmpty()) {
                val digits = target.replace(Regex("""[\s\-()]"""), "")
                val isNum = digits.isNotEmpty() && digits.all { it.isDigit() || it == '+' } && digits.count { it.isDigit() } >= 3
                return if (isNum) ToolIntent.CallNumber(digits) else ToolIntent.CallContact(target)
            }
        }

        // Outgoing Calls ("call Rahul", "call 9876543210", "call my mother")
        val hasCompoundConnector = Regex(
            """\s+(?:and\s+then|then|after\s+that|followed\s+by|aur\s+phir|uske\s+baad)\s+""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(stripped)
        val callPrefixes = listOf("call ", "dial ", "phone ")
        if (!hasCompoundConnector) {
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
        }

        // 2. Semantic Personal Memory (English + Hindi)
        if (stripped in setOf(
                "don't remember this", "dont remember this", "don't remember this conversation",
                "dont remember this conversation", "do not remember this", "do not remember this conversation",
                "is baat ko yaad mat rakhna", "ise yaad mat rakhna", "इसे याद मत रखना",
                "इस बातचीत को याद मत रखना", "इस बातचीत को याद मत रखो"
            )
        ) {
            return ToolIntent.DoNotRememberConversation
        }

        for (prefix in MEMORY_PREFIXES) {
            if (stripped.startsWith(prefix)) {
                val content = strippedOriginal.substring(prefix.length).replace(Regex("""[?!.]+$"""), "").trim()
                if (content.isNotEmpty()) return ToolIntent.SaveMemory(content)
            }
        }

        // Update memory: "Update my preferred programming language to Java" or "Update memory about bike to my bike color is emerald green"
        Regex("""^(?:update|change)\s+(?:my\s+)?(?:memory\s+(?:about\s+)?)?(.+?)\s+(?:memory\s+)?to\s+(.+)$""", RegexOption.IGNORE_CASE)
            .matchEntire(strippedOriginal)?.let { m ->
                val target = m.groupValues[1].trim()
                val newVal = m.groupValues[2].replace(Regex("""[?!.]+$"""), "").trim()
                if (target.isNotEmpty() && newVal.isNotEmpty() && !target.contains("volume")) {
                    val formattedNew = if (newVal.contains(" is ", ignoreCase = true) ||
                        newVal.contains(" are ", ignoreCase = true) ||
                        newVal.startsWith("my ", ignoreCase = true)
                    ) {
                        newVal
                    } else {
                        "$target is $newVal"
                    }
                    return ToolIntent.UpdateMemory(target, formattedNew)
                }
            }

        // Delete / forget memory: "Forget my old project details"
        Regex("""^(?:forget|delete memory(?: about)?|remove memory(?: about)?)\s+(?:my\s+|about\s+)?(.+)$""", RegexOption.IGNORE_CASE)
            .matchEntire(strippedOriginal)?.let { m ->
                val target = m.groupValues[1].replace(Regex("""[?!.]+$"""), "").trim()
                if (target.isNotEmpty()) return ToolIntent.DeleteMemory(target)
            }
        Regex("""^(.+?)\s+(?:ki\s+)?(?:memory|baat)\s+bhool\s+jao$""", RegexOption.IGNORE_CASE)
            .matchEntire(stripped)?.let { m ->
                val target = m.groupValues[1].trim()
                if (target.isNotEmpty()) return ToolIntent.DeleteMemory(target)
            }

        // List memories
        if (stripped in setOf(
                "list my memories", "show my memories", "what are my memories", "read my memories",
                "meri memories dikhao", "मेरी यादें दिखाओ", "what do you remember about me", "mere baare mein kya yaad hai"
            )
        ) {
            return ToolIntent.ListMemories
        }

        // Search personal memory locally
        Regex("""^what do you remember about\s+(.+)$""", RegexOption.IGNORE_CASE)
            .matchEntire(stripped)?.let { m ->
                val q = m.groupValues[1].trim()
                if (q.isNotEmpty()) return ToolIntent.SearchMemory(q)
            }
        if (stripped.contains("which programming language do i prefer") ||
            stripped.contains("what project am i currently working on") ||
            stripped.contains("name of my previous project") ||
            stripped.contains("continue my project from where we stopped") ||
            stripped.startsWith("search memory ") ||
            stripped.startsWith("search my memories for ")
        ) {
            val cleanedQuery = stripped
                .removePrefix("search memory ")
                .removePrefix("search my memories for ")
                .trim()
            return ToolIntent.SearchMemory(cleanedQuery.ifEmpty { stripped })
        }

        // 3. Scheduled Reminders (natural clock/tomorrow/ISO/relative MUST run before plain NOTE_PREFIXES)
        if (stripped in setOf("cancel my next reminder", "cancel the next reminder")) {
            return ToolIntent.CancelNextReminder
        }
        val move = Regex("^reschedule my next reminder in (\\d+) (minute|minutes|hour|hours)$").matchEntire(stripped)
        if (move != null) {
            val n = move.groupValues[1].toIntOrNull()
            if (n != null && n in 1..10080) {
                return ToolIntent.RescheduleNextReminder(
                    System.currentTimeMillis() + n * if (move.groupValues[2].startsWith("hour")) 3_600_000L else 60_000L
                )
            }
        }

        NaturalTimeParser.parseReminder(stripped)?.let { parsed ->
            return ToolIntent.ScheduleReminder(parsed.text, parsed.atMillis)
        }

        // Plain notes & reminder-without-time fallback
        for (prefix in NOTE_PREFIXES) {
            if (stripped.startsWith(prefix)) {
                val content = strippedOriginal.substring(prefix.length).trim()
                if (content.isNotEmpty()) return ToolIntent.SaveNote(content)
            }
        }
        if (stripped in setOf(
                "what are my notes", "read my notes", "list my notes", "list notes",
                "show my notes", "show notes", "what are my reminders", "read my reminders",
                "list reminders", "my notes", "my reminders"
            )
        ) {
            return ToolIntent.ListNotes
        }
        if (stripped in setOf(
                "clear notes", "clear my notes", "delete all notes",
                "clear reminders", "clear my reminders", "delete all reminders"
            )
        ) {
            return ToolIntent.ClearNotes
        }

        // 4. Alarm scheduling (English + Hinglish)
        HINDI_ALARM_REGEX.matchEntire(stripped)?.let { match ->
            val rawHour = match.groupValues[1].toIntOrNull()
            val minute = match.groupValues[2].toIntOrNull() ?: 0
            if (rawHour != null && rawHour in 0..23 && minute in 0..59) {
                val isEvening = stripped.contains("shaam") || stripped.contains("raat")
                val hour24 = when {
                    isEvening && rawHour in 1..11 -> rawHour + 12
                    else -> rawHour
                }
                return ToolIntent.SetAlarm(hour24 = hour24, minute = minute)
            }
        }
        ALARM_REGEX.find(stripped)?.let { match ->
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

        // 4.5 Device Control: Flashlight, Volume, Connectivity/Settings panels, Notifications, SMS
        if (stripped in setOf(
                "turn on flashlight", "turn on the flashlight", "flashlight on", "torch on", "turn on torch",
                "enable flashlight", "flashlight jalao", "torch jalao", "फ़्लैशलाइट चालू करो"
            )
        ) {
            return ToolIntent.SetFlashlight(true)
        }
        if (stripped in setOf(
                "turn off flashlight", "turn off the flashlight", "flashlight off", "torch off", "turn off torch",
                "disable flashlight", "flashlight band karo", "torch band karo", "फ़्लैशलाइट बंद करो"
            )
        ) {
            return ToolIntent.SetFlashlight(false)
        }

        // Volume percent control: "set media volume to 40 percent", "set ring volume to 80%"
        Regex("""^set\s+(media|ring|ringer|alarm|notification|notifications)\s+volume\s+(?:to\s+)?(\d{1,3})\s*(?:%|percent)?$""", RegexOption.IGNORE_CASE)
            .matchEntire(stripped)?.let { m ->
                val stream = parseVolumeStream(m.groupValues[1])
                val pct = m.groupValues[2].toIntOrNull()
                if (stream != null && pct != null && pct in 0..100) {
                    return ToolIntent.SetVolumePercent(stream, pct)
                }
            }
        Regex("""^(?:what(?:'s| is)\s+(?:my\s+|the\s+)?|read\s+|check\s+)(media|ring|ringer|alarm|notification|notifications)\s+volume$""", RegexOption.IGNORE_CASE)
            .matchEntire(stripped)?.let { m ->
                parseVolumeStream(m.groupValues[1])?.let { return ToolIntent.ReadVolume(it) }
            }

        // Notification Assistant
        Regex("""^(?:summarize|summarise)\s+(?:my\s+|recent\s+|latest\s+)?notifications(?:\s+from\s+(.+))?$""", RegexOption.IGNORE_CASE)
            .matchEntire(stripped)?.let { m ->
                val filter = m.groupValues[1].trim().takeIf { it.isNotBlank() }
                return ToolIntent.ReadNotifications(appFilter = filter, summarize = true)
            }
        Regex("""^(?:read|check|show)\s+(?:my\s+)?(?:recent\s+|latest\s+)?notifications(?:\s+from\s+(.+))?$""", RegexOption.IGNORE_CASE)
            .matchEntire(stripped)?.let { m ->
                val filter = m.groupValues[1].trim().takeIf { it.isNotBlank() }
                return ToolIntent.ReadNotifications(appFilter = filter, summarize = false)
            }
        if (stripped in setOf("mere notifications padho", "notifications padho", "नोटिफिकेशन पढ़ो")) {
            return ToolIntent.ReadNotifications(appFilter = null, summarize = false)
        }

        // SMS Assistance (English + Hinglish)
        HINDI_SMS_CONTACT_REGEX.matchEntire(strippedOriginal)?.let { m ->
            val target = m.groupValues[1].trim()
            if (target.isNotEmpty()) return ToolIntent.PrepareSms(target, "")
        }
        Regex("""^send\s+(.+?)\s+(?:a\s+)?message\s+saying\s+(.+)$""", RegexOption.IGNORE_CASE)
            .matchEntire(strippedOriginal)?.let { m ->
                val target = m.groupValues[1].trim()
                val body = m.groupValues[2].replace(Regex("""[?!.]+$"""), "").trim()
                if (target.isNotEmpty()) return ToolIntent.PrepareSms(target, body)
            }
        Regex("""^(?:message|text)\s+(.+?)\s+saying\s+(.+)$""", RegexOption.IGNORE_CASE)
            .matchEntire(strippedOriginal)?.let { m ->
                val target = m.groupValues[1].trim()
                val body = m.groupValues[2].replace(Regex("""[?!.]+$"""), "").trim()
                if (target.isNotEmpty()) return ToolIntent.PrepareSms(target, body)
            }
        Regex("""^(?:prepare\s+(?:a\s+)?(?:message|sms|text)\s+(?:for|to)|open\s+(?:a\s+)?(?:message|sms|text)\s+(?:for|to)|send\s+(?:a\s+)?(?:message|sms|text)\s+(?:for|to)|text|message)\s+(.+)$""", RegexOption.IGNORE_CASE)
            .matchEntire(strippedOriginal)?.let { m ->
                val target = m.groupValues[1].replace(Regex("""[?!.,]+$"""), "").trim()
                if (target.isNotEmpty() && !target.equals("me", ignoreCase = true)) {
                    return ToolIntent.PrepareSms(target, "")
                }
            }

        // Direct honest system toggles -> official settings panels (Android prohibits silent toggle)
        if (stripped in setOf("turn on bluetooth", "turn off bluetooth", "enable bluetooth", "disable bluetooth", "bluetooth on", "bluetooth off")) {
            return ToolIntent.OpenSettings(SettingsTarget.BLUETOOTH)
        }
        if (stripped in setOf("turn on wifi", "turn on wi-fi", "turn off wifi", "turn off wi-fi", "open internet panel", "wifi panel")) {
            return ToolIntent.OpenSettings(SettingsTarget.WIFI_PANEL)
        }

        // 5. Settings shortcuts
        if (stripped.contains("setting")) {
            return when {
                stripped.contains("wi-fi") || stripped.contains("wifi") ->
                    ToolIntent.OpenSettings(SettingsTarget.WIFI)
                stripped.contains("bluetooth") ->
                    ToolIntent.OpenSettings(SettingsTarget.BLUETOOTH)
                stripped.contains("battery") ->
                    ToolIntent.OpenSettings(SettingsTarget.BATTERY)
                stripped.contains("display") ->
                    ToolIntent.OpenSettings(SettingsTarget.DISPLAY)
                stripped.contains("brightness") ->
                    ToolIntent.OpenSettings(SettingsTarget.BRIGHTNESS)
                stripped.contains("vibration") ->
                    ToolIntent.OpenSettings(SettingsTarget.VIBRATION)
                stripped.contains("sound") ->
                    ToolIntent.OpenSettings(SettingsTarget.SOUND)
                stripped.contains("do not disturb") || stripped.contains("dnd") ->
                    ToolIntent.OpenSettings(SettingsTarget.DND)
                stripped.contains("location") ->
                    ToolIntent.OpenSettings(SettingsTarget.LOCATION)
                stripped.contains("notification access") ->
                    ToolIntent.OpenSettings(SettingsTarget.NOTIFICATION_LISTENER)
                stripped.contains("app settings") || stripped.contains("app info") ->
                    ToolIntent.OpenSettings(SettingsTarget.APP_DETAILS)
                stripped.startsWith("open ") || stripped.startsWith("go to ") || stripped.startsWith("show ") ||
                    stripped.endsWith("kholo") ->
                    ToolIntent.OpenSettings(SettingsTarget.MAIN)
                else -> ToolIntent.GeneralChat
            }
        }

        // 6. Read-only device info tools (English + common Hindi phrasings)
        if (isTimeOrDateQuery(stripped)) return ToolIntent.GetTimeDate
        if (isBatteryQuery(stripped)) return ToolIntent.GetBatteryStatus
        if (isStorageQuery(stripped)) return ToolIntent.GetStorageInfo
        if (isConnectivityQuery(stripped)) return ToolIntent.GetConnectivityStatus
        if (isDeviceInfoQuery(stripped)) return ToolIntent.GetDeviceInfo

        // 7. Share text action
        if (stripped.startsWith("share this ") || stripped.startsWith("share message ")) {
            val content = strippedOriginal.substringAfter(' ').substringAfter(' ').trim()
            if (content.isNotEmpty()) return ToolIntent.ShareText(content)
        }

        // 8. Website or app launch
        if (stripped.startsWith("open ") || stripped.startsWith("launch ") || stripped.startsWith("go to website ")) {
            val targetRaw = when {
                stripped.startsWith("open website ") -> strippedOriginal.substring(13).trim()
                stripped.startsWith("go to website ") -> strippedOriginal.substring(14).trim()
                stripped.startsWith("open ") -> strippedOriginal.substring(5).trim()
                else -> strippedOriginal.substring(7).trim()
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

    private fun stripWakePrefixPreservingCase(input: String): String {
        val prefixes = listOf("hey eve, ", "hey eve ", "eve, ", "eve ")
        for (p in prefixes) {
            if (input.startsWith(p, ignoreCase = true)) {
                return input.substring(p.length).trim()
            }
        }
        return input
    }

    private fun stripPoliteFillerPreservingCase(input: String): String {
        var current = input
        for (p in POLITE_FILLER_PREFIXES) {
            if (current.startsWith(p, ignoreCase = true)) {
                current = current.substring(p.length).trim()
            }
        }
        return current
    }

    private fun isTimeOrDateQuery(q: String): Boolean {
        val phrases = listOf(
            "what time is it", "what's the time", "whats the time", "tell me the time",
            "current time", "time now", "what date is it", "what is the date",
            "what's today's date", "whats todays date", "what is today's date",
            "what day is today", "today's date", "todays date",
            "samay kya hua", "time kya hua", "aaj ki tarikh", "aaj kaun sa din", "समय क्या", "तारीख क्या"
        )
        return phrases.any { q == it || q.startsWith("$it ") }
    }

    private fun isBatteryQuery(q: String): Boolean {
        if (q.contains("how do") || q.contains("why does") || q.contains("explain")) return false
        val triggers = listOf(
            "battery level", "battery status", "battery percentage",
            "my battery", "check battery", "how much battery",
            "is my phone charging", "is it charging",
            "battery kitni hai", "battery kitna hai", "बैटरी कितनी"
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

    private fun isStorageQuery(q: String): Boolean {
        val triggers = listOf(
            "how much storage", "free storage", "available storage", "storage info",
            "storage information", "storage space", "internal storage", "storage kitni hai", "स्टोरेज कितनी"
        )
        return triggers.any { q.contains(it) }
    }

    private fun parseVolumeStream(raw: String): VolumeStream? = when (raw.lowercase()) {
        "media" -> VolumeStream.MEDIA
        "ring", "ringer" -> VolumeStream.RING
        "alarm" -> VolumeStream.ALARM
        "notification", "notifications" -> VolumeStream.NOTIFICATION
        else -> null
    }

    private fun isDeviceInfoQuery(q: String): Boolean {
        val triggers = listOf(
            "device info", "device information", "what phone is this",
            "phone model", "android version", "system info"
        )
        return triggers.any { q.contains(it) }
    }
}

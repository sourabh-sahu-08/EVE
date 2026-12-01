package com.eve.assistant.tools

import com.eve.assistant.calling.CallManager
import com.eve.assistant.calling.PlaceCallResult
import com.eve.assistant.calling.model.CallLogEntry
import com.eve.assistant.calling.model.CallType
import com.eve.assistant.calling.model.ContactEntry
import com.eve.assistant.calling.model.ContactNumber
import com.eve.assistant.calling.model.ContactSearchResult
import com.eve.assistant.calling.repository.CallLogRepository
import com.eve.assistant.calling.repository.ContactRepository
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

sealed interface PendingResolutionOutcome {
    data class PromptNextStep(val result: ToolResult) : PendingResolutionOutcome
    data class ReadyForConfirmation(val pendingAction: PendingToolAction) : PendingResolutionOutcome
    data class Terminal(val result: ToolResult) : PendingResolutionOutcome
    data object NotRelevant : PendingResolutionOutcome
}

/**
 * Handles phone calls, multi-turn contact/number disambiguation, local call history
 * intelligence, redialing, and in-call controls strictly on-device.
 */
class CallTool(
    private val callManager: CallManager,
    private val contactRepository: ContactRepository,
    private val callLogRepository: CallLogRepository? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val timeZone: TimeZone = TimeZone.getDefault(),
    private val candidateTtlMs: Long = 120_000L
) {

    private sealed interface PendingResolution {
        val expiresAtMs: Long

        data class AwaitingContactChoice(
            val candidates: List<ContactEntry>,
            override val expiresAtMs: Long
        ) : PendingResolution

        data class AwaitingNumberChoice(
            val contact: ContactEntry,
            val numbers: List<ContactNumber>,
            override val expiresAtMs: Long
        ) : PendingResolution
    }

    private var pendingResolution: PendingResolution? = null

    fun hasPendingResolution(): Boolean = pendingResolution != null

    fun clearPendingResolution() {
        pendingResolution = null
    }

    fun prepareCallContact(contactName: String): PendingToolAction {
        pendingResolution = null
        if (!contactRepository.hasPermission()) {
            return PendingToolAction(
                toolId = "call_contact",
                confirmationPrompt = "I need permission to read your contacts to call $contactName. Please grant Contacts permission in Settings.",
                execute = {
                    ToolResult(
                        handled = true,
                        toolId = "call_contact",
                        spokenResponse = "Contacts permission is required."
                    )
                }
            )
        }

        return when (val search = contactRepository.searchByName(contactName)) {
            is ContactSearchResult.NoMatch -> {
                PendingToolAction(
                    toolId = "call_contact",
                    confirmationPrompt = "I couldn't find any contact named $contactName in your contacts.",
                    execute = {
                        ToolResult(
                            handled = true,
                            toolId = "call_contact",
                            spokenResponse = "I couldn't find any contact named $contactName in your contacts."
                        )
                    }
                )
            }
            is ContactSearchResult.PermissionDenied -> {
                PendingToolAction(
                    toolId = "call_contact",
                    confirmationPrompt = "Contacts permission is required to search for $contactName.",
                    execute = {
                        ToolResult(
                            handled = true,
                            toolId = "call_contact",
                            spokenResponse = "Contacts permission is required."
                        )
                    }
                )
            }
            is ContactSearchResult.MultipleContacts -> {
                val topCandidates = search.contacts.take(5)
                pendingResolution = PendingResolution.AwaitingContactChoice(
                    candidates = topCandidates,
                    expiresAtMs = clockMs() + candidateTtlMs
                )
                val names = topCandidates.take(3).joinToString(", ") { it.displayName }
                PendingToolAction(
                    toolId = "call_contact",
                    confirmationPrompt = "I found multiple contacts matching $contactName: $names. Which one would you like to call?",
                    execute = {
                        ToolResult(
                            handled = true,
                            toolId = "call_contact",
                            spokenResponse = "Please specify which contact: $names."
                        )
                    }
                )
            }
            is ContactSearchResult.MultipleNumbers -> {
                pendingResolution = PendingResolution.AwaitingNumberChoice(
                    contact = search.contact,
                    numbers = search.numbers,
                    expiresAtMs = clockMs() + candidateTtlMs
                )
                val numbersList = search.numbers.joinToString(", ") {
                    "${it.typeLabel} ending in ${it.number.takeLast(4)}"
                }
                PendingToolAction(
                    toolId = "call_contact",
                    confirmationPrompt = "${search.contact.displayName} has multiple numbers: $numbersList. Which one would you like me to call?",
                    execute = {
                        ToolResult(
                            handled = true,
                            toolId = "call_contact",
                            spokenResponse = "Please specify which number: $numbersList."
                        )
                    }
                )
            }
            is ContactSearchResult.SingleMatch -> {
                buildConfirmedCallAction(search.contact, search.selectedNumber)
            }
        }
    }

    /**
     * Resolves user follow-up utterances when selecting among ambiguous contacts or multiple numbers.
     * Supports cancellation, expiration, ordinal picks, label picks, and partial name matching.
     */
    fun tryResolvePending(rawInput: String): PendingResolutionOutcome {
        val current = pendingResolution ?: return PendingResolutionOutcome.NotRelevant
        val trimmed = rawInput.trim()
        val normalized = trimmed.lowercase(Locale.US).replace(Regex("""[?!.,।]+$"""), "").trim()

        if (normalized in setOf("no", "nope", "nah", "cancel", "stop", "never mind", "nevermind", "abort")) {
            pendingResolution = null
            return PendingResolutionOutcome.Terminal(
                ToolResult(
                    handled = true,
                    toolId = "action_cancelled",
                    spokenResponse = "Okay, I cancelled that call."
                )
            )
        }

        if (clockMs() > current.expiresAtMs) {
            pendingResolution = null
            val looksLikeSelection = looksLikeDisambiguationReply(normalized, current)
            return if (looksLikeSelection) {
                PendingResolutionOutcome.Terminal(
                    ToolResult(
                        handled = true,
                        toolId = "call_contact",
                        spokenResponse = "That contact selection expired. Please say who you want to call again."
                    )
                )
            } else {
                PendingResolutionOutcome.NotRelevant
            }
        }

        return when (current) {
            is PendingResolution.AwaitingContactChoice -> resolveContactChoice(normalized, current)
            is PendingResolution.AwaitingNumberChoice -> resolveNumberChoice(normalized, current)
        }
    }

    private fun resolveContactChoice(
        normalized: String,
        state: PendingResolution.AwaitingContactChoice
    ): PendingResolutionOutcome {
        val ordinal = parseOrdinal(normalized)
        val matched: List<ContactEntry> = if (ordinal != null && ordinal in 1..state.candidates.size) {
            listOf(state.candidates[ordinal - 1])
        } else {
            val exact = state.candidates.filter { it.displayName.equals(normalized, ignoreCase = true) }
            if (exact.size == 1) {
                exact
            } else {
                state.candidates.filter { it.displayName.contains(normalized, ignoreCase = true) }
            }
        }

        return when {
            matched.isEmpty() -> PendingResolutionOutcome.NotRelevant
            matched.size > 1 -> {
                val names = matched.joinToString(", ") { it.displayName }
                PendingResolutionOutcome.PromptNextStep(
                    ToolResult(
                        handled = true,
                        toolId = "call_contact",
                        spokenResponse = "That matches more than one contact: $names. Which exact one should I call?"
                    )
                )
            }
            else -> {
                val chosen = matched.first()
                if (chosen.numbers.size == 1) {
                    pendingResolution = null
                    PendingResolutionOutcome.ReadyForConfirmation(
                        buildConfirmedCallAction(chosen, chosen.numbers.first())
                    )
                } else {
                    pendingResolution = PendingResolution.AwaitingNumberChoice(
                        contact = chosen,
                        numbers = chosen.numbers,
                        expiresAtMs = clockMs() + candidateTtlMs
                    )
                    val numbersList = chosen.numbers.joinToString(", ") {
                        "${it.typeLabel} ending in ${it.number.takeLast(4)}"
                    }
                    PendingResolutionOutcome.PromptNextStep(
                        ToolResult(
                            handled = true,
                            toolId = "call_contact",
                            spokenResponse = "${chosen.displayName} has multiple numbers: $numbersList. Which one?"
                        )
                    )
                }
            }
        }
    }

    private fun resolveNumberChoice(
        normalized: String,
        state: PendingResolution.AwaitingNumberChoice
    ): PendingResolutionOutcome {
        val ordinal = parseOrdinal(normalized)
        val chosenNumber: ContactNumber? = when {
            ordinal != null && ordinal in 1..state.numbers.size -> state.numbers[ordinal - 1]
            else -> {
                val byLabel = state.numbers.filter {
                    it.typeLabel.equals(normalized, ignoreCase = true) ||
                        normalized.contains(it.typeLabel.lowercase(Locale.US))
                }
                val digits = normalized.filter { it.isDigit() }
                val byDigits = if (digits.length >= 3) {
                    state.numbers.filter { it.cleanNumber.endsWith(digits) || it.cleanNumber == digits }
                } else emptyList()

                when {
                    byLabel.size == 1 -> byLabel.first()
                    byDigits.size == 1 -> byDigits.first()
                    else -> null
                }
            }
        }

        if (chosenNumber == null) {
            return PendingResolutionOutcome.NotRelevant
        }

        pendingResolution = null
        return PendingResolutionOutcome.ReadyForConfirmation(
            buildConfirmedCallAction(state.contact, chosenNumber)
        )
    }

    private fun buildConfirmedCallAction(contact: ContactEntry, number: ContactNumber): PendingToolAction {
        return PendingToolAction(
            toolId = "call_contact",
            confirmationPrompt = "Do you want me to call ${contact.displayName} (${number.typeLabel}) at ${number.number}?",
            execute = {
                when (val result = callManager.placeCall(number.number, contact.displayName)) {
                    is PlaceCallResult.Success -> {
                        val confirmed = result.confirmedByTelecom || callManager.activeCallState.value.isCallActive
                        ToolResult(
                            handled = true,
                            toolId = "call_contact",
                            spokenResponse = if (confirmed) {
                                "Calling ${contact.displayName} now."
                            } else {
                                "Requested Android to call ${contact.displayName}."
                            }
                        )
                    }
                    is PlaceCallResult.EmergencyRedirect -> ToolResult(
                        handled = true,
                        toolId = "call_contact",
                        spokenResponse = "Routing emergency call directly to system platform dialer."
                    )
                    is PlaceCallResult.PermissionRequired -> ToolResult(
                        handled = true,
                        toolId = "call_contact",
                        spokenResponse = "Call permission is needed. Please grant phone permission in Settings."
                    )
                    is PlaceCallResult.Error -> ToolResult(
                        handled = true,
                        toolId = "call_contact",
                        spokenResponse = "Could not place call: ${result.message}"
                    )
                }
            }
        )
    }

    private fun looksLikeDisambiguationReply(normalized: String, state: PendingResolution): Boolean {
        if (parseOrdinal(normalized) != null) return true
        return when (state) {
            is PendingResolution.AwaitingContactChoice ->
                state.candidates.any { it.displayName.contains(normalized, ignoreCase = true) }
            is PendingResolution.AwaitingNumberChoice ->
                state.numbers.any {
                    normalized.contains(it.typeLabel.lowercase(Locale.US)) ||
                        (normalized.filter { c -> c.isDigit() }.let { d -> d.length >= 3 && it.cleanNumber.endsWith(d) })
                }
        }
    }

    private fun parseOrdinal(normalized: String): Int? = when (normalized) {
        "1", "one", "first", "the first one", "first one" -> 1
        "2", "two", "second", "the second one", "second one" -> 2
        "3", "three", "third", "the third one", "third one" -> 3
        "4", "four", "fourth" -> 4
        "5", "five", "fifth" -> 5
        else -> null
    }

    fun prepareCallNumber(phoneNumber: String): PendingToolAction {
        pendingResolution = null
        if (callManager.isEmergencyNumber(phoneNumber)) {
            return PendingToolAction(
                toolId = "call_number",
                confirmationPrompt = "Emergency number detected. Routing directly to system dialer.",
                execute = {
                    callManager.placeCall(phoneNumber)
                    ToolResult(
                        handled = true,
                        toolId = "call_number",
                        spokenResponse = "Connecting to emergency services."
                    )
                }
            )
        }

        return PendingToolAction(
            toolId = "call_number",
            confirmationPrompt = "Do you want me to dial $phoneNumber?",
            execute = {
                when (val result = callManager.placeCall(phoneNumber)) {
                    is PlaceCallResult.Success -> {
                        val confirmed = result.confirmedByTelecom || callManager.activeCallState.value.isCallActive
                        ToolResult(
                            handled = true,
                            toolId = "call_number",
                            spokenResponse = if (confirmed) {
                                "Dialing $phoneNumber now."
                            } else {
                                "Requested Android to dial $phoneNumber."
                            }
                        )
                    }
                    is PlaceCallResult.EmergencyRedirect -> ToolResult(
                        handled = true,
                        toolId = "call_number",
                        spokenResponse = "Connecting to emergency services."
                    )
                    is PlaceCallResult.PermissionRequired -> ToolResult(
                        handled = true,
                        toolId = "call_number",
                        spokenResponse = "Phone call permission is required to dial."
                    )
                    is PlaceCallResult.Error -> ToolResult(
                        handled = true,
                        toolId = "call_number",
                        spokenResponse = "Failed to place call: ${result.message}"
                    )
                }
            }
        )
    }

    fun prepareRedial(): PendingToolAction {
        pendingResolution = null
        val lastOutgoing = if (callLogRepository?.hasPermission() == true) {
            callLogRepository.getLastOutgoingCall()
        } else null
        val targetNumber = lastOutgoing?.number ?: callManager.getLastOutgoingNumber()
        val targetName = lastOutgoing?.cachedName

        if (targetNumber.isNullOrBlank()) {
            return PendingToolAction(
                toolId = "redial_call",
                confirmationPrompt = "There are no recent outgoing calls to redial.",
                execute = {
                    ToolResult(
                        handled = true,
                        toolId = "redial_call",
                        spokenResponse = "There are no recent outgoing calls to redial."
                    )
                }
            )
        }

        val prompt = if (!targetName.isNullOrBlank()) {
            "Do you want to redial $targetName at $targetNumber?"
        } else {
            "Do you want to redial $targetNumber?"
        }

        return PendingToolAction(
            toolId = "redial_call",
            confirmationPrompt = prompt,
            execute = {
                when (val result = callManager.placeCall(targetNumber, targetName)) {
                    is PlaceCallResult.Success -> {
                        val confirmed = result.confirmedByTelecom || callManager.activeCallState.value.isCallActive
                        ToolResult(
                            handled = true,
                            toolId = "redial_call",
                            spokenResponse = if (confirmed) {
                                "Redialing ${targetName ?: targetNumber} now."
                            } else {
                                "Requested Android to redial ${targetName ?: targetNumber}."
                            }
                        )
                    }
                    is PlaceCallResult.EmergencyRedirect -> ToolResult(
                        handled = true,
                        toolId = "redial_call",
                        spokenResponse = "Routing emergency call to system dialer."
                    )
                    is PlaceCallResult.PermissionRequired -> ToolResult(
                        handled = true,
                        toolId = "redial_call",
                        spokenResponse = "Phone call permission is required."
                    )
                    is PlaceCallResult.Error -> ToolResult(
                        handled = true,
                        toolId = "redial_call",
                        spokenResponse = "Redial failed: ${result.message}"
                    )
                }
            }
        )
    }

    fun searchContact(query: String): ToolResult {
        if (!contactRepository.hasPermission()) {
            return ToolResult(
                handled = true,
                toolId = "search_contact",
                spokenResponse = "I need Contacts permission to search your address book."
            )
        }
        return when (val search = contactRepository.searchByName(query)) {
            is ContactSearchResult.NoMatch -> ToolResult(
                handled = true,
                toolId = "search_contact",
                spokenResponse = "I couldn't find any contacts matching $query."
            )
            is ContactSearchResult.PermissionDenied -> ToolResult(
                handled = true,
                toolId = "search_contact",
                spokenResponse = "Contacts permission is required."
            )
            is ContactSearchResult.SingleMatch -> {
                val c = search.contact
                val n = search.selectedNumber
                ToolResult(
                    handled = true,
                    toolId = "search_contact",
                    spokenResponse = "Found ${c.displayName}: ${n.typeLabel} ${n.number}."
                )
            }
            is ContactSearchResult.MultipleNumbers -> {
                val c = search.contact
                val numbers = search.numbers.joinToString(", ") { "${it.typeLabel}: ${it.number}" }
                ToolResult(
                    handled = true,
                    toolId = "search_contact",
                    spokenResponse = "${c.displayName} has ${search.numbers.size} numbers: $numbers."
                )
            }
            is ContactSearchResult.MultipleContacts -> {
                val list = search.contacts.take(4).joinToString(", ") { it.displayName }
                ToolResult(
                    handled = true,
                    toolId = "search_contact",
                    spokenResponse = "Found multiple contacts: $list."
                )
            }
        }
    }

    // -------------------------------------------------------------------------
    // Local Call History Intelligence (never uploads call logs to cloud AI)
    // -------------------------------------------------------------------------

    fun queryCallsYesterday(): ToolResult {
        val repo = requireCallLogRepo() ?: return permissionDeniedCallLogResult()
        val now = clockMs()
        val startOfToday = Calendar.getInstance(timeZone).apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val startOfYesterday = Calendar.getInstance(timeZone).apply {
            timeInMillis = startOfToday
            add(Calendar.DAY_OF_YEAR, -1)
        }.timeInMillis

        val yesterdayCalls = repo.getCallsInRange(startOfYesterday, startOfToday)
            .filter { it.type in setOf(CallType.INCOMING, CallType.MISSED, CallType.REJECTED) }

        if (yesterdayCalls.isEmpty()) {
            return ToolResult(true, "call_history", "No one called you yesterday.")
        }

        val summary = yesterdayCalls.take(5).joinToString(", ") { entry ->
            val name = resolveCallerName(entry)
            val label = if (entry.type == CallType.MISSED) " (missed)" else ""
            "$name$label"
        }
        val suffix = if (yesterdayCalls.size > 5) " and ${yesterdayCalls.size - 5} more." else "."
        return ToolResult(
            handled = true,
            toolId = "call_history",
            spokenResponse = "Yesterday you received ${yesterdayCalls.size} ${if (yesterdayCalls.size == 1) "call" else "calls"}: $summary$suffix"
        )
    }

    fun queryMissedCalls(countOnly: Boolean): ToolResult {
        val repo = requireCallLogRepo() ?: return permissionDeniedCallLogResult()
        val missed = repo.getRecentCalls(limit = 100).filter { it.type == CallType.MISSED }

        if (missed.isEmpty()) {
            return ToolResult(true, "call_history", "You have no missed calls.")
        }
        if (countOnly) {
            return ToolResult(
                handled = true,
                toolId = "call_history",
                spokenResponse = "You have ${missed.size} missed ${if (missed.size == 1) "call" else "calls"}."
            )
        }
        val names = missed.take(5).joinToString(", ") { entry ->
            "${resolveCallerName(entry)} at ${formatTimestamp(entry.timestampMillis)}"
        }
        return ToolResult(
            handled = true,
            toolId = "call_history",
            spokenResponse = "You have ${missed.size} missed ${if (missed.size == 1) "call" else "calls"}. Latest: $names."
        )
    }

    fun queryLastCaller(): ToolResult {
        val repo = requireCallLogRepo() ?: return permissionDeniedCallLogResult()
        val last = repo.getRecentCalls(limit = 50)
            .filter { it.type in setOf(CallType.INCOMING, CallType.MISSED, CallType.REJECTED) }
            .maxByOrNull { it.timestampMillis }
            ?: return ToolResult(true, "call_history", "No recent incoming or missed calls found.")

        val caller = resolveCallerName(last)
        val status = when (last.type) {
            CallType.MISSED -> "missed call from"
            CallType.REJECTED -> "declined call from"
            else -> "call from"
        }
        return ToolResult(
            handled = true,
            toolId = "call_history",
            spokenResponse = "Your last caller was $caller ($status) on ${formatTimestamp(last.timestampMillis)}."
        )
    }

    fun queryContactLastCall(contactQuery: String): ToolResult {
        val repo = requireCallLogRepo() ?: return permissionDeniedCallLogResult()
        val needle = contactQuery.trim()
        val allRecent = repo.getRecentCalls(limit = 200)
        val matched = allRecent.filter { entry ->
            val resolved = resolveCallerName(entry)
            resolved.contains(needle, ignoreCase = true) || entry.number.contains(needle)
        }.maxByOrNull { it.timestampMillis }

        if (matched == null) {
            return ToolResult(
                handled = true,
                toolId = "call_history",
                spokenResponse = "I couldn't find any recent calls involving $contactQuery."
            )
        }

        val name = resolveCallerName(matched)
        val direction = when (matched.type) {
            CallType.OUTGOING -> "you called $name"
            CallType.MISSED -> "you missed a call from $name"
            CallType.REJECTED -> "a call from $name was rejected"
            else -> "$name called you"
        }
        return ToolResult(
            handled = true,
            toolId = "call_history",
            spokenResponse = "Last time $direction on ${formatTimestamp(matched.timestampMillis)}."
        )
    }

    fun queryRecentOutgoingCalls(): ToolResult {
        val repo = requireCallLogRepo() ?: return permissionDeniedCallLogResult()
        val outgoing = repo.getRecentCalls(limit = 100)
            .filter { it.type == CallType.OUTGOING }
            .sortedByDescending { it.timestampMillis }

        if (outgoing.isEmpty()) {
            return ToolResult(true, "call_history", "You have no recent outgoing calls.")
        }
        val list = outgoing.take(5).joinToString(", ") { entry ->
            "${resolveCallerName(entry)} at ${formatTimestamp(entry.timestampMillis)}"
        }
        return ToolResult(
            handled = true,
            toolId = "call_history",
            spokenResponse = "Your recent outgoing calls: $list."
        )
    }

    private fun requireCallLogRepo(): CallLogRepository? {
        val repo = callLogRepository ?: return null
        return if (repo.hasPermission()) repo else null
    }

    private fun permissionDeniedCallLogResult(): ToolResult {
        return ToolResult(
            handled = true,
            toolId = "permission_required",
            spokenResponse = "I need Call Log permission to read your call history. Please grant it in Call Management or Settings."
        )
    }

    private fun resolveCallerName(entry: CallLogEntry): String {
        val cached = entry.cachedName?.trim()
        if (!cached.isNullOrEmpty()) return cached
        if (contactRepository.hasPermission()) {
            val contact = contactRepository.getContactByNumber(entry.number)
            if (contact != null && contact.displayName.isNotBlank()) return contact.displayName
        }
        return entry.number
    }

    private fun formatTimestamp(epochMs: Long): String {
        val fmt = SimpleDateFormat("MMM d, h:mm a", Locale.US).apply {
            this.timeZone = this@CallTool.timeZone
        }
        return fmt.format(Date(epochMs))
    }

    fun answerCall(): ToolResult {
        val answered = callManager.answerCall()
        return ToolResult(
            handled = true,
            toolId = "in_call_control",
            spokenResponse = if (answered) "Answering call." else "There is no incoming call to answer."
        )
    }

    fun rejectCall(): ToolResult {
        val rejected = callManager.rejectCall()
        return ToolResult(
            handled = true,
            toolId = "in_call_control",
            spokenResponse = if (rejected) "Call declined." else "There is no incoming call to decline."
        )
    }

    fun endCall(): ToolResult {
        val ended = callManager.hangUp()
        return ToolResult(
            handled = true,
            toolId = "in_call_control",
            spokenResponse = if (ended) "Ending call." else "There is no active call to end."
        )
    }

    fun setMuted(muted: Boolean): ToolResult {
        val success = callManager.setMuted(muted)
        return ToolResult(
            handled = true,
            toolId = "in_call_control",
            spokenResponse = if (success) {
                if (muted) "Call muted." else "Call unmuted."
            } else {
                "No active call or dialer control to mute."
            }
        )
    }

    fun setSpeaker(speakerOn: Boolean): ToolResult {
        val success = callManager.setSpeakerOn(speakerOn)
        return ToolResult(
            handled = true,
            toolId = "in_call_control",
            spokenResponse = if (success) {
                if (speakerOn) "Speaker turned on." else "Speaker turned off."
            } else {
                "No active call or dialer control to switch speaker."
            }
        )
    }
}

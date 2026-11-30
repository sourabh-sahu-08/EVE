package com.eve.assistant.tools

import com.eve.assistant.calling.CallManager
import com.eve.assistant.calling.PlaceCallResult
import com.eve.assistant.calling.model.ContactSearchResult
import com.eve.assistant.calling.repository.CallLogRepository
import com.eve.assistant.calling.repository.ContactRepository

/**
 * Handles phone calls, contact resolution, redialing, and in-call controls as an on-device assistant tool.
 */
class CallTool(
    private val callManager: CallManager,
    private val contactRepository: ContactRepository,
    private val callLogRepository: CallLogRepository? = null
) {

    fun prepareCallContact(contactName: String): PendingToolAction {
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
                val names = search.contacts.take(3).joinToString(", ") { it.displayName }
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
                val contact = search.contact
                val number = search.selectedNumber
                PendingToolAction(
                    toolId = "call_contact",
                    confirmationPrompt = "Do you want me to call ${contact.displayName} at ${number.number}?",
                    execute = {
                        when (val result = callManager.placeCall(number.number, contact.displayName)) {
                            is PlaceCallResult.Success -> ToolResult(
                                handled = true,
                                toolId = "call_contact",
                                spokenResponse = "Calling ${contact.displayName} now."
                            )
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
        }
    }

    fun prepareCallNumber(phoneNumber: String): PendingToolAction {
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
                    is PlaceCallResult.Success -> ToolResult(
                        handled = true,
                        toolId = "call_number",
                        spokenResponse = "Dialing $phoneNumber now."
                    )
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
        val lastOutgoing = callLogRepository?.getLastOutgoingCall()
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
                    is PlaceCallResult.Success -> ToolResult(
                        handled = true,
                        toolId = "redial_call",
                        spokenResponse = "Redialing ${targetName ?: targetNumber} now."
                    )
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
                "No active call to mute."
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
                "No active call to switch speaker."
            }
        )
    }
}

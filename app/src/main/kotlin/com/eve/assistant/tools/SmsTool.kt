package com.eve.assistant.tools

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.eve.assistant.calling.model.ContactEntry
import com.eve.assistant.calling.model.ContactNumber
import com.eve.assistant.calling.model.ContactSearchResult
import com.eve.assistant.calling.repository.ContactRepository
import java.util.Locale

interface SmsLauncher {
    fun openSmsComposer(phoneNumber: String, messageBody: String): LaunchResult
}

class AndroidSmsLauncher(private val context: Context) : SmsLauncher {

    private val appContext = context.applicationContext

    override fun openSmsComposer(phoneNumber: String, messageBody: String): LaunchResult {
        val clean = phoneNumber.replace(Regex("""[^\d+]"""), "")
        if (clean.isBlank()) {
            return LaunchResult(false, "A valid phone number is required to prepare an SMS.")
        }
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(clean)}")).apply {
            putExtra("sms_body", messageBody)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(appContext.packageManager) == null) {
            return LaunchResult(false, "No SMS messaging app was found on this device.")
        }
        return runCatching {
            appContext.startActivity(intent)
            LaunchResult(true, "Opened your messaging app with a draft for $clean. Please review and press send.")
        }.getOrElse {
            LaunchResult(false, "Unable to open messaging app: ${it.localizedMessage ?: "system restriction"}")
        }
    }
}

/**
 * Prepares SMS drafts locally via contact resolution and ACTION_SENDTO.
 * Never silently sends messages and never accesses SEND_SMS.
 */
class SmsTool(
    private val smsLauncher: SmsLauncher,
    private val contactRepository: ContactRepository,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val candidateTtlMs: Long = 120_000L
) {

    private sealed interface PendingSmsResolution {
        val expiresAtMs: Long
        val messageBody: String

        data class AwaitingContact(
            val candidates: List<ContactEntry>,
            override val messageBody: String,
            override val expiresAtMs: Long
        ) : PendingSmsResolution

        data class AwaitingNumber(
            val contact: ContactEntry,
            val numbers: List<ContactNumber>,
            override val messageBody: String,
            override val expiresAtMs: Long
        ) : PendingSmsResolution
    }

    private var pending: PendingSmsResolution? = null

    fun hasPendingResolution(): Boolean = pending != null

    fun clearPendingResolution() {
        pending = null
    }

    fun prepareSms(contactOrNumber: String, messageBody: String): PendingToolAction {
        pending = null
        val trimmed = contactOrNumber.trim()
        val cleanDigits = trimmed.replace(Regex("""[\s\-()]"""), "")
        val isPhoneNumber = cleanDigits.isNotEmpty() && cleanDigits.all { it.isDigit() || it == '+' } && cleanDigits.count { it.isDigit() } >= 3

        if (isPhoneNumber) {
            return buildConfirmationAction(displayName = cleanDigits, number = cleanDigits, messageBody = messageBody)
        }

        if (!contactRepository.hasPermission()) {
            return PendingToolAction(
                toolId = "prepare_sms",
                confirmationPrompt = "I need Contacts permission to look up $trimmed before preparing an SMS.",
                execute = {
                    ToolResult(true, "prepare_sms", "Contacts permission is required.")
                }
            )
        }

        return when (val search = contactRepository.searchByName(trimmed)) {
            is ContactSearchResult.NoMatch -> PendingToolAction(
                toolId = "prepare_sms",
                confirmationPrompt = "I couldn't find any contact named $trimmed in your contacts.",
                execute = {
                    ToolResult(true, "prepare_sms", "I couldn't find any contact named $trimmed.")
                }
            )
            is ContactSearchResult.PermissionDenied -> PendingToolAction(
                toolId = "prepare_sms",
                confirmationPrompt = "Contacts permission is required to prepare SMS for $trimmed.",
                execute = {
                    ToolResult(true, "prepare_sms", "Contacts permission is required.")
                }
            )
            is ContactSearchResult.MultipleContacts -> {
                val top = search.contacts.take(5)
                pending = PendingSmsResolution.AwaitingContact(top, messageBody, clockMs() + candidateTtlMs)
                val names = top.take(3).joinToString(", ") { it.displayName }
                PendingToolAction(
                    toolId = "prepare_sms",
                    confirmationPrompt = "I found multiple contacts matching $trimmed: $names. Which one should I prepare the message for?",
                    execute = {
                        ToolResult(true, "prepare_sms", "Please specify which contact: $names.")
                    }
                )
            }
            is ContactSearchResult.MultipleNumbers -> {
                pending = PendingSmsResolution.AwaitingNumber(search.contact, search.numbers, messageBody, clockMs() + candidateTtlMs)
                val nums = search.numbers.joinToString(", ") { "${it.typeLabel} ending in ${it.number.takeLast(4)}" }
                PendingToolAction(
                    toolId = "prepare_sms",
                    confirmationPrompt = "${search.contact.displayName} has multiple numbers: $nums. Which number should I message?",
                    execute = {
                        ToolResult(true, "prepare_sms", "Please specify which number: $nums.")
                    }
                )
            }
            is ContactSearchResult.SingleMatch -> {
                buildConfirmationAction(search.contact.displayName, search.selectedNumber.number, messageBody)
            }
        }
    }

    fun tryResolvePending(rawInput: String): PendingResolutionOutcome {
        val current = pending ?: return PendingResolutionOutcome.NotRelevant
        val normalized = rawInput.trim().lowercase(Locale.US).replace(Regex("""[?!.,।]+$"""), "").trim()

        if (normalized in setOf("no", "nope", "nah", "cancel", "stop", "never mind", "nevermind", "abort")) {
            pending = null
            return PendingResolutionOutcome.Terminal(
                ToolResult(true, "action_cancelled", "Okay, I cancelled preparing that message.")
            )
        }

        if (clockMs() > current.expiresAtMs) {
            pending = null
            return PendingResolutionOutcome.Terminal(
                ToolResult(true, "prepare_sms", "That SMS contact selection expired. Please try again.")
            )
        }

        return when (current) {
            is PendingSmsResolution.AwaitingContact -> {
                val matched = current.candidates.filter { it.displayName.contains(normalized, ignoreCase = true) }
                when {
                    matched.isEmpty() -> PendingResolutionOutcome.NotRelevant
                    matched.size > 1 -> PendingResolutionOutcome.PromptNextStep(
                        ToolResult(true, "prepare_sms", "More than one contact matched. Which exact name should I message?")
                    )
                    else -> {
                        val c = matched.first()
                        if (c.numbers.size == 1) {
                            pending = null
                            PendingResolutionOutcome.ReadyForConfirmation(
                                buildConfirmationAction(c.displayName, c.numbers.first().number, current.messageBody)
                            )
                        } else {
                            pending = PendingSmsResolution.AwaitingNumber(c, c.numbers, current.messageBody, clockMs() + candidateTtlMs)
                            val nums = c.numbers.joinToString(", ") { "${it.typeLabel} ending in ${it.number.takeLast(4)}" }
                            PendingResolutionOutcome.PromptNextStep(
                                ToolResult(true, "prepare_sms", "${c.displayName} has multiple numbers: $nums. Which one?")
                            )
                        }
                    }
                }
            }
            is PendingSmsResolution.AwaitingNumber -> {
                val chosen = current.numbers.firstOrNull {
                    it.typeLabel.equals(normalized, ignoreCase = true) ||
                        normalized.contains(it.typeLabel.lowercase(Locale.US))
                } ?: return PendingResolutionOutcome.NotRelevant
                pending = null
                PendingResolutionOutcome.ReadyForConfirmation(
                    buildConfirmationAction(current.contact.displayName, chosen.number, current.messageBody)
                )
            }
        }
    }

    private fun buildConfirmationAction(displayName: String, number: String, messageBody: String): PendingToolAction {
        val preview = if (messageBody.isBlank()) {
            "Do you want me to open a message draft to $displayName at $number? Say yes to confirm or no to cancel."
        } else {
            "Prepare an SMS to $displayName ($number) saying: \"$messageBody\"? Say yes to open your messaging app."
        }
        return PendingToolAction(
            toolId = "prepare_sms",
            confirmationPrompt = preview,
            execute = {
                val res = smsLauncher.openSmsComposer(number, messageBody)
                ToolResult(handled = true, toolId = "prepare_sms", spokenResponse = res.message)
            }
        )
    }
}

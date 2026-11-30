package com.eve.assistant.calling

import com.eve.assistant.calling.model.ActiveCallState
import com.eve.assistant.calling.model.CallLogEntry
import com.eve.assistant.calling.model.CallStateEnum
import com.eve.assistant.calling.model.CallType
import com.eve.assistant.calling.model.ContactEntry
import com.eve.assistant.calling.model.ContactNumber
import com.eve.assistant.calling.model.ContactSearchResult
import com.eve.assistant.calling.repository.CallLogRepository
import com.eve.assistant.calling.repository.ContactRepository
import com.eve.assistant.calling.service.CallStateHolder
import com.eve.assistant.tools.CallTool
import com.eve.assistant.tools.IntentClassifier
import com.eve.assistant.tools.ToolExecutor
import com.eve.assistant.tools.ToolIntent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FakeContactRepository(
    var permissionGranted: Boolean = true,
    private val contacts: MutableList<ContactEntry> = mutableListOf()
) : ContactRepository {

    fun addContact(contact: ContactEntry) {
        contacts.add(contact)
    }

    override fun hasPermission(): Boolean = permissionGranted

    override fun searchByName(query: String): ContactSearchResult {
        if (!permissionGranted) return ContactSearchResult.PermissionDenied
        val trimmed = query.trim()
        val matches = contacts.filter { it.displayName.contains(trimmed, ignoreCase = true) }
        return when {
            matches.isEmpty() -> ContactSearchResult.NoMatch
            matches.size == 1 -> {
                val c = matches.first()
                if (c.numbers.size == 1) {
                    ContactSearchResult.SingleMatch(c, c.numbers.first())
                } else {
                    ContactSearchResult.MultipleNumbers(c, c.numbers)
                }
            }
            else -> ContactSearchResult.MultipleContacts(matches)
        }
    }

    override fun getAllContacts(limit: Int): List<ContactEntry> = contacts.take(limit)

    override fun getContactByNumber(phoneNumber: String): ContactEntry? {
        val clean = phoneNumber.replace(Regex("""[^\d+]"""), "")
        return contacts.firstOrNull { c -> c.numbers.any { it.cleanNumber == clean } }
    }
}

class FakeCallManager(
    var defaultDialer: Boolean = true,
    var callPermission: Boolean = true
) : CallManager {

    private val _state = MutableStateFlow(ActiveCallState())
    override val activeCallState: StateFlow<ActiveCallState> = _state

    var lastPlacedCallNumber: String? = null
    var lastPlacedCallName: String? = null
    var emergencyRedirected: String? = null
    var dialerOpenedWith: String? = null
    var answered: Boolean = false
    var rejected: Boolean = false
    var hungUp: Boolean = false
    var isMutedState: Boolean = false
    var isSpeakerState: Boolean = false
    var fakeLastOutgoing: String? = null

    override fun isDefaultDialer(): Boolean = defaultDialer
    override fun hasCallPermission(): Boolean = callPermission

    override fun isEmergencyNumber(number: String): Boolean {
        val clean = number.replace(Regex("""[^\d+]"""), "")
        return clean in setOf("112", "911", "100", "101", "102", "108", "999")
    }

    override fun placeCall(phoneNumber: String, contactName: String?): PlaceCallResult {
        if (isEmergencyNumber(phoneNumber)) {
            emergencyRedirected = phoneNumber
            return PlaceCallResult.EmergencyRedirect(phoneNumber)
        }
        if (!callPermission) {
            return PlaceCallResult.PermissionRequired("android.permission.CALL_PHONE")
        }
        lastPlacedCallNumber = phoneNumber
        lastPlacedCallName = contactName
        fakeLastOutgoing = phoneNumber
        _state.value = ActiveCallState(
            callState = CallStateEnum.ACTIVE,
            remoteNumber = phoneNumber,
            remoteDisplayName = contactName ?: phoneNumber
        )
        return PlaceCallResult.Success(phoneNumber, contactName)
    }

    override fun openDialer(phoneNumber: String?) {
        dialerOpenedWith = phoneNumber
    }

    override fun answerCall(): Boolean {
        answered = true
        _state.value = _state.value.copy(callState = CallStateEnum.ACTIVE)
        return true
    }

    override fun rejectCall(): Boolean {
        rejected = true
        _state.value = ActiveCallState()
        return true
    }

    override fun hangUp(): Boolean {
        hungUp = true
        _state.value = ActiveCallState()
        return true
    }

    override fun setMuted(muted: Boolean): Boolean {
        isMutedState = muted
        _state.value = _state.value.copy(isMuted = muted)
        return true
    }

    override fun setSpeakerOn(speakerOn: Boolean): Boolean {
        isSpeakerState = speakerOn
        _state.value = _state.value.copy(isSpeakerOn = speakerOn)
        return true
    }

    override fun getLastOutgoingNumber(): String? = fakeLastOutgoing
}

class FakeCallLogRepository(
    var permissionGranted: Boolean = true,
    private val logs: MutableList<CallLogEntry> = mutableListOf()
) : CallLogRepository {

    fun addLog(entry: CallLogEntry) {
        logs.add(entry)
    }

    override fun hasPermission(): Boolean = permissionGranted

    override fun getRecentCalls(limit: Int): List<CallLogEntry> = logs.take(limit)

    override fun getLastOutgoingCall(): CallLogEntry? {
        return logs.lastOrNull { it.type == CallType.OUTGOING }
    }
}

class CallManagementTest {

    private lateinit var classifier: IntentClassifier
    private lateinit var fakeContacts: FakeContactRepository
    private lateinit var fakeCallManager: FakeCallManager
    private lateinit var fakeCallLog: FakeCallLogRepository
    private lateinit var callTool: CallTool
    private lateinit var executor: ToolExecutor

    @Before
    fun setUp() {
        classifier = IntentClassifier()
        fakeContacts = FakeContactRepository()
        fakeCallManager = FakeCallManager()
        fakeCallLog = FakeCallLogRepository()
        callTool = CallTool(fakeCallManager, fakeContacts, fakeCallLog)
        executor = ToolExecutor(
            classifier = classifier,
            callTool = callTool,
            permissionGranted = { true }
        )
    }

    @Test
    fun testIntentClassificationForCalls() {
        // Outgoing call by name
        val intentContact = classifier.classify("call Rahul")
        assertTrue(intentContact is ToolIntent.CallContact)
        assertEquals("rahul", (intentContact as ToolIntent.CallContact).contactName)

        val intentMother = classifier.classify("EVE, call my mother")
        assertTrue(intentMother is ToolIntent.CallContact)
        assertEquals("my mother", (intentMother as ToolIntent.CallContact).contactName)

        // Outgoing call by number
        val intentNumber = classifier.classify("call 9876543210")
        assertTrue(intentNumber is ToolIntent.CallNumber)
        assertEquals("9876543210", (intentNumber as ToolIntent.CallNumber).phoneNumber)

        val intentDial = classifier.classify("dial +919876543210")
        assertTrue(intentDial is ToolIntent.CallNumber)
        assertEquals("+919876543210", (intentDial as ToolIntent.CallNumber).phoneNumber)

        // Redial
        val intentRedial = classifier.classify("redial the last number")
        assertEquals(ToolIntent.RedialLastCall, intentRedial)

        val intentRedialShort = classifier.classify("redial")
        assertEquals(ToolIntent.RedialLastCall, intentRedialShort)

        // Contact search
        val intentSearch = classifier.classify("search contact Alice")
        assertTrue(intentSearch is ToolIntent.SearchContact)
        assertEquals("alice", (intentSearch as ToolIntent.SearchContact).query)

        // In-call audio controls
        assertEquals(ToolIntent.AnswerIncomingCall, classifier.classify("answer call"))
        assertEquals(ToolIntent.RejectIncomingCall, classifier.classify("reject call"))
        assertEquals(ToolIntent.EndActiveCall, classifier.classify("hang up"))
        assertEquals(ToolIntent.MuteActiveCall(true), classifier.classify("mute call"))
        assertEquals(ToolIntent.MuteActiveCall(false), classifier.classify("unmute call"))
        assertEquals(ToolIntent.ToggleSpeaker(true), classifier.classify("turn on speaker"))
        assertEquals(ToolIntent.ToggleSpeaker(false), classifier.classify("turn off speaker"))
    }

    @Test
    fun testCallContactConfirmationAndExecution() {
        fakeContacts.addContact(
            ContactEntry(
                id = "1",
                displayName = "Rahul Sharma",
                numbers = listOf(ContactNumber(number = "9876543210", typeLabel = "Mobile"))
            )
        )

        // Step 1: Initial call command prompts for confirmation
        val promptResult = executor.tryHandle("call Rahul")
        assertNotNull(promptResult)
        assertTrue(promptResult!!.requiresConfirmation)
        assertTrue(promptResult.spokenResponse.contains("Rahul Sharma"))
        assertTrue(promptResult.spokenResponse.contains("9876543210"))
        assertTrue(executor.hasPendingConfirmation())

        // Step 2: User confirms with "yes"
        val confirmResult = executor.tryHandle("yes")
        assertNotNull(confirmResult)
        assertFalse(confirmResult!!.requiresConfirmation)
        assertTrue(confirmResult.spokenResponse.contains("Calling Rahul Sharma"))
        assertEquals("9876543210", fakeCallManager.lastPlacedCallNumber)
        assertFalse(executor.hasPendingConfirmation())
    }

    @Test
    fun testCallContactCancellation() {
        fakeContacts.addContact(
            ContactEntry(
                id = "1",
                displayName = "Rahul Sharma",
                numbers = listOf(ContactNumber(number = "9876543210", typeLabel = "Mobile"))
            )
        )

        executor.tryHandle("call Rahul")
        assertTrue(executor.hasPendingConfirmation())

        // User cancels
        val cancelResult = executor.tryHandle("no")
        assertNotNull(cancelResult)
        assertTrue(cancelResult!!.spokenResponse.contains("cancelled"))
        assertFalse(executor.hasPendingConfirmation())
        assertEquals(null, fakeCallManager.lastPlacedCallNumber)
    }

    @Test
    fun testAmbiguousDuplicateContactsHandling() {
        fakeContacts.addContact(
            ContactEntry(
                id = "1",
                displayName = "Rahul Sharma",
                numbers = listOf(ContactNumber(number = "9876543210"))
            )
        )
        fakeContacts.addContact(
            ContactEntry(
                id = "2",
                displayName = "Rahul Verma",
                numbers = listOf(ContactNumber(number = "9876543211"))
            )
        )

        val result = executor.tryHandle("call Rahul")
        assertNotNull(result)
        // EVE must NEVER guess a contact: it must prompt the user to specify
        assertTrue(result!!.spokenResponse.contains("multiple contacts"))
        assertTrue(result.spokenResponse.contains("Rahul Sharma"))
        assertTrue(result.spokenResponse.contains("Rahul Verma"))
        assertEquals(null, fakeCallManager.lastPlacedCallNumber)
    }

    @Test
    fun testMultipleNumbersForContactHandling() {
        fakeContacts.addContact(
            ContactEntry(
                id = "1",
                displayName = "Rahul",
                numbers = listOf(
                    ContactNumber(number = "9876543210", typeLabel = "Mobile"),
                    ContactNumber(number = "0112345678", typeLabel = "Work")
                )
            )
        )

        val result = executor.tryHandle("call Rahul")
        assertNotNull(result)
        // EVE must ask which number when a contact has multiple numbers
        assertTrue(result!!.spokenResponse.contains("multiple numbers"))
        assertTrue(result.spokenResponse.contains("Mobile"))
        assertTrue(result.spokenResponse.contains("Work"))
        assertEquals(null, fakeCallManager.lastPlacedCallNumber)
    }

    @Test
    fun testContactNotFound() {
        val result = executor.tryHandle("call NonExistentPerson")
        assertNotNull(result)
        assertTrue(result!!.spokenResponse.contains("couldn't find any contact"))
        assertEquals(null, fakeCallManager.lastPlacedCallNumber)
    }

    @Test
    fun testDirectNumberCallAndEmergencyRedirection() {
        // Direct number calling with confirmation
        val directResult = executor.tryHandle("call 9876543210")
        assertNotNull(directResult)
        assertTrue(directResult!!.requiresConfirmation)
        assertTrue(directResult.spokenResponse.contains("dial 9876543210"))

        val confirmed = executor.tryHandle("yes")
        assertNotNull(confirmed)
        assertEquals("9876543210", fakeCallManager.lastPlacedCallNumber)

        // Emergency call: must NEVER be intercepted, simulated or blocked
        val emergencyResult = executor.tryHandle("call 112")
        assertNotNull(emergencyResult)
        assertTrue(emergencyResult!!.spokenResponse.contains("emergency", ignoreCase = true))
        // Confirming routes directly to platform
        executor.tryHandle("yes")
        assertEquals("112", fakeCallManager.emergencyRedirected)
    }

    @Test
    fun testRedialFeature() {
        // Redial when no outgoing calls exist
        val noCallResult = executor.tryHandle("redial")
        assertNotNull(noCallResult)
        assertTrue(noCallResult!!.spokenResponse.contains("no recent outgoing calls"))

        // Add an outgoing call to the log
        fakeCallLog.addLog(
            CallLogEntry(
                id = 101,
                number = "9876543210",
                cachedName = "Rahul",
                type = CallType.OUTGOING,
                timestampMillis = System.currentTimeMillis() - 60000,
                durationSeconds = 45
            )
        )

        val redialPrompt = executor.tryHandle("redial")
        assertNotNull(redialPrompt)
        assertTrue(redialPrompt!!.requiresConfirmation)
        assertTrue(redialPrompt.spokenResponse.contains("Rahul"))
        assertTrue(redialPrompt.spokenResponse.contains("9876543210"))

        val confirmedRedial = executor.tryHandle("yes")
        assertNotNull(confirmedRedial)
        assertEquals("9876543210", fakeCallManager.lastPlacedCallNumber)
    }

    @Test
    fun testInCallAudioControls() {
        val ans = executor.tryHandle("answer call")
        assertNotNull(ans)
        assertTrue(fakeCallManager.answered)

        val mute = executor.tryHandle("mute call")
        assertNotNull(mute)
        assertTrue(fakeCallManager.isMutedState)

        val unmute = executor.tryHandle("unmute call")
        assertNotNull(unmute)
        assertFalse(fakeCallManager.isMutedState)

        val speaker = executor.tryHandle("turn on speaker")
        assertNotNull(speaker)
        assertTrue(fakeCallManager.isSpeakerState)

        val hangup = executor.tryHandle("hang up")
        assertNotNull(hangup)
        assertTrue(fakeCallManager.hungUp)
    }

    @Test
    fun testCallStateHolderReactiveState() {
        CallStateHolder.reset()
        assertEquals(CallStateEnum.IDLE, CallStateHolder.callState.value.callState)

        CallStateHolder.simulateStateForTest(
            ActiveCallState(
                callState = CallStateEnum.RINGING,
                remoteNumber = "9876543210",
                remoteDisplayName = "Incoming Tester"
            )
        )
        assertTrue(CallStateHolder.callState.value.isIncomingRinging)
        assertTrue(CallStateHolder.callState.value.isCallActive)

        CallStateHolder.simulateStateForTest(
            ActiveCallState(
                callState = CallStateEnum.ACTIVE,
                remoteNumber = "9876543210",
                remoteDisplayName = "Incoming Tester",
                durationSeconds = 15
            )
        )
        assertFalse(CallStateHolder.callState.value.isIncomingRinging)
        assertTrue(CallStateHolder.callState.value.isCallActive)
        assertEquals(15L, CallStateHolder.callState.value.durationSeconds)

        CallStateHolder.reset()
        assertEquals(CallStateEnum.IDLE, CallStateHolder.callState.value.callState)
    }
}
